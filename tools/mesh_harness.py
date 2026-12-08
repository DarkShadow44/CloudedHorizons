#!/usr/bin/env python3
"""Headless test harness for the cloud generation and meshing shaders.

Runs the mod's actual shaders (generate.fsh + noise.fsh, mesh.comp count/EMIT, mesh_scan.comp) from
src/main/resources with the same uniforms and dispatches as CloudRenderer.generateLayers / buildMesh, then reads
back the face count the same way as CloudRenderer.checkFaceCount and decodes the face buffer for a breakdown.

Needs Python 3, numpy and PyOpenGL, plus an EGL driver with OpenGL 4.3 (a GPU driver, or Mesa's llvmpipe for a
software run; llvmpipe is slow, so use --size to test a smaller field).

Usage:
  tools/mesh_harness.py [settings] [--size N] [--set key=value ...]

settings is a *.clouds.txt preset or a cloudedhorizons.cfg; without it the Config defaults are used.
--set overrides preset keys (height, cutoff, softness, edgeFade, morphSpeed, baseY), e.g. --set softness=0.
--screenshot out.png also draws the mesh with mesh.vsh/mesh.fsh and cloud_composite.fsh (see --camera, --yaw,
--pitch, --fov, --resolution); e.g. a far side view: --camera 0,500,-11200 --yaw 180 --pitch 0.
"""

import argparse
import ctypes
import os
import re
import sys
import time

os.environ.setdefault("PYOPENGL_PLATFORM", "egl")
os.environ.setdefault("EGL_PLATFORM", "surfaceless")

import numpy as np
from OpenGL import EGL, GL

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SHADERS = os.path.join(ROOT, "src", "main", "resources", "assets", "cloudedhorizons", "shaders")

# Mirrors CloudRenderer.
VOXEL_SIZE = 8
FIELD_SIZE = 2560
MAX_LAYERS = 128
CHUNK_SIZE = 32
MAX_FACES = 1 << 26
CHUNK_BYTES = 16
SEED = 1
MAX_NOISE_LAYERS = 8

DIRECTIONS = ["+X", "-X", "+Y", "-Y", "+Z", "-Z"]


class Settings:
    """Config defaults (Config.java); a NoiseLayer is [scaleX, scaleY, scaleZ, multiplier, offset, visible]."""

    def __init__(self):
        self.field_height = 24
        self.cutoff = 0.3
        self.softness = 0.1
        self.edge_fade = 0.0
        self.morph_speed = 0.02
        self.base_y = 160.0
        self.layers = [[32.0, 32.0, 32.0, 1.0, 0.0, True]]

    def set(self, key, value):
        key = key.strip().lower()
        if key == "height":
            self.field_height = int(value)
        elif key == "cutoff":
            self.cutoff = float(value)
        elif key == "softness":
            self.softness = float(value)
        elif key == "edgefade":
            self.edge_fade = float(value)
        elif key == "morphspeed":
            self.morph_speed = float(value)
        elif key == "basey":
            self.base_y = float(value)
        else:
            raise ValueError("unknown key '%s'" % key)


def load_preset(text, s):
    """Same format as CloudPreset.apply."""
    layers = []
    for i, line in enumerate(text.splitlines()):
        line = line.split("#", 1)[0].strip()
        if not line:
            continue
        if "=" not in line:
            raise ValueError("line %d: expected key = value" % (i + 1))
        key, value = (p.strip() for p in line.split("=", 1))
        if key.lower() == "layer":
            parts = [p.strip() for p in value.split(",")]
            if len(parts) not in (5, 6):
                raise ValueError("line %d: layer needs 5 values (+ hidden)" % (i + 1))
            visible = not (len(parts) == 6 and parts[5].lower() == "hidden")
            layers.append([float(p) for p in parts[:5]] + [visible])
        else:
            s.set(key, value)
    if layers:
        s.layers = layers[:MAX_NOISE_LAYERS]


def load_cfg(text, s):
    """Reads the clouds category of a Forge cloudedhorizons.cfg, like Config.synchronize."""
    path = []
    values = {}
    for raw in text.splitlines():
        line = raw.split("#", 1)[0].strip()
        if not line:
            continue
        if line.endswith("{"):
            path.append(line[:-1].strip())
        elif line == "}":
            path.pop()
        else:
            m = re.match(r"[A-Z]:\"?([^=\"]+)\"?=(.*)", line)
            if m:
                values[".".join(path + [m.group(1)])] = m.group(2).strip()
    if "clouds.fieldHeight" in values:
        s.field_height = int(values["clouds.fieldHeight"])
    for key, attr in (("cutoff", "cutoff"), ("softness", "softness"), ("edgeFade", "edge_fade"),
                      ("morphSpeed", "morph_speed"), ("height", "base_y")):
        if "clouds." + key in values:
            setattr(s, attr, float(values["clouds." + key]))
    count = max(1, min(MAX_NOISE_LAYERS, int(values.get("clouds.layerCount", "1"))))
    layers = []
    for i in range(count):
        c = "clouds.layer%d." % (i + 1)
        d = [32.0, 32.0, 32.0, 1.0, 0.0]
        layer = [float(values.get(c + k, d[j])) for j, k in enumerate(("scaleX", "scaleY", "scaleZ", "multiplier", "offset"))]
        layer.append(values.get(c + "visible", "true").lower() == "true")
        layers.append(layer)
    s.layers = layers


def create_context():
    display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
    major, minor = EGL.EGLint(), EGL.EGLint()
    if not EGL.eglInitialize(display, ctypes.pointer(major), ctypes.pointer(minor)):
        raise RuntimeError("eglInitialize failed")
    config = EGL.EGLConfig()
    count = EGL.EGLint()
    attribs = (EGL.EGLint * 3)(EGL.EGL_RENDERABLE_TYPE, EGL.EGL_OPENGL_BIT, EGL.EGL_NONE)
    EGL.eglChooseConfig(display, attribs, ctypes.pointer(config), 1, ctypes.pointer(count))
    EGL.eglBindAPI(EGL.EGL_OPENGL_API)
    ctx_attribs = (EGL.EGLint * 7)(
        EGL.EGL_CONTEXT_MAJOR_VERSION, 4, EGL.EGL_CONTEXT_MINOR_VERSION, 3,
        EGL.EGL_CONTEXT_OPENGL_PROFILE_MASK, EGL.EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT, EGL.EGL_NONE)
    ctx = EGL.eglCreateContext(display, config, EGL.EGL_NO_CONTEXT, ctx_attribs)
    if not ctx or not EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, ctx):
        raise RuntimeError("could not create an OpenGL 4.3 core context")


def compile_shader(kind, name, define=None):
    """Like CloudRenderer.compileShader: the #define goes right after the #version line."""
    with open(os.path.join(SHADERS, name), encoding="utf-8") as f:
        source = f.read()
    if define is not None:
        eol = source.index("\n") + 1
        source = source[:eol] + "#define " + define + "\n" + source[eol:]
    shader = GL.glCreateShader(kind)
    GL.glShaderSource(shader, source)
    GL.glCompileShader(shader)
    if not GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS):
        raise RuntimeError("Compile failed (%s): %s" % (name, GL.glGetShaderInfoLog(shader).decode()))
    return shader


def link(shaders, name):
    program = GL.glCreateProgram()
    for shader in shaders:
        GL.glAttachShader(program, shader)
    GL.glLinkProgram(program)
    for shader in shaders:
        GL.glDeleteShader(shader)
    if not GL.glGetProgramiv(program, GL.GL_LINK_STATUS):
        raise RuntimeError("Link failed (%s): %s" % (name, GL.glGetProgramInfoLog(program).decode()))
    return program


def create_program(vertex, *fragments):
    shaders = [compile_shader(GL.GL_VERTEX_SHADER, vertex)]
    shaders += [compile_shader(GL.GL_FRAGMENT_SHADER, f) for f in fragments]
    return link(shaders, ", ".join((vertex,) + fragments))


def create_compute_program(name, define=None):
    return link([compile_shader(GL.GL_COMPUTE_SHADER, name, define)], name)


def loc(program, name):
    return GL.glGetUniformLocation(program, name)


def generate(s, size, layers, evolve):
    """CloudRenderer.allocateTextures + generateLayers for the whole field."""
    texture = GL.glGenTextures(1)
    GL.glBindTexture(GL.GL_TEXTURE_3D, texture)
    for p, v in ((GL.GL_TEXTURE_MIN_FILTER, GL.GL_NEAREST), (GL.GL_TEXTURE_MAG_FILTER, GL.GL_NEAREST),
                 (GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE), (GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE),
                 (GL.GL_TEXTURE_WRAP_R, GL.GL_CLAMP_TO_EDGE), (GL.GL_TEXTURE_MAX_LEVEL, 0)):
        GL.glTexParameteri(GL.GL_TEXTURE_3D, p, v)
    GL.glTexImage3D(GL.GL_TEXTURE_3D, 0, GL.GL_R8, size, size, layers, 0, GL.GL_RED, GL.GL_UNSIGNED_BYTE, None)
    GL.glBindTexture(GL.GL_TEXTURE_3D, 0)

    program = create_program("fullscreen.vsh", "generate.fsh", "noise.fsh")
    vao = GL.glGenVertexArrays(1)
    fbo = GL.glGenFramebuffers(1)
    GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, fbo)
    GL.glViewport(0, 0, size, size)
    GL.glDisable(GL.GL_DEPTH_TEST)
    GL.glDisable(GL.GL_BLEND)
    GL.glDisable(GL.GL_CULL_FACE)

    origin = -size * VOXEL_SIZE / 2.0
    GL.glUseProgram(program)
    GL.glUniform1f(loc(program, "uVS"), VOXEL_SIZE)
    GL.glUniform2f(loc(program, "uOriginXZ"), origin, origin)
    GL.glUniform1ui(loc(program, "uSeed"), SEED)
    GL.glUniform1i(loc(program, "uNoiseLayers"), len(s.layers))
    for i, (sx, sy, sz, mul, off, visible) in enumerate(s.layers):
        GL.glUniform3f(loc(program, "uLayerScale[%d]" % i), sx, sy, sz)
        GL.glUniform2f(loc(program, "uLayerMulOffset[%d]" % i), mul if visible else 0.0, off if visible else 0.0)
    GL.glUniform1f(loc(program, "uCutoff"), s.cutoff)
    GL.glUniform1f(loc(program, "uEdgeFade"), s.edge_fade)
    GL.glUniform1f(loc(program, "uSoftness"), s.softness)
    GL.glUniform1i(loc(program, "uLayers"), layers)
    GL.glUniform1f(loc(program, "uEvolve"), evolve % 1000.0)
    layer_location = loc(program, "uLayer")

    GL.glBindVertexArray(vao)
    for layer in range(layers):
        GL.glFramebufferTextureLayer(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, texture, 0, layer)
        if layer == 0 and GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) != GL.GL_FRAMEBUFFER_COMPLETE:
            raise RuntimeError("Voxel framebuffer incomplete")
        GL.glUniform1i(layer_location, layer)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    GL.glBindVertexArray(0)
    GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
    GL.glFinish()
    return texture


def create_buffer(target, nbytes):
    buffer = GL.glGenBuffers(1)
    GL.glBindBuffer(target, buffer)
    GL.glBufferData(target, nbytes, None, GL.GL_DYNAMIC_DRAW)
    GL.glBindBuffer(target, 0)
    return buffer


def read_buffer(buffer, offset, nbytes, dtype):
    GL.glBindBuffer(GL.GL_SHADER_STORAGE_BUFFER, buffer)
    data = GL.glGetBufferSubData(GL.GL_SHADER_STORAGE_BUFFER, offset, nbytes)
    GL.glBindBuffer(GL.GL_SHADER_STORAGE_BUFFER, 0)
    return np.frombuffer(bytes(data), dtype=dtype)


def mesh(texture, size, layers, face_capacity, keep=False):
    """
    CloudRenderer.createMeshBuffers + buildMesh + checkFaceCount. Returns (total faces, faces as uint32 pairs), plus
    the (face, draw) buffers if keep is set; the caller then deletes them.
    """
    count_program = create_compute_program("mesh.comp")
    emit_program = create_compute_program("mesh.comp", "EMIT")
    scan_program = create_compute_program("mesh_scan.comp")
    chunks_x = size // CHUNK_SIZE
    chunks = chunks_x * chunks_x

    # The real buffer holds MAX_FACES; the harness allocates only what it reads back, and the shaders still get
    # uCapacity = MAX_FACES, so faces past face_capacity would be written out of bounds. Keep face_capacity at the
    # face count from a count pass (done below) or at MAX_FACES.
    face_buffer = create_buffer(GL.GL_SHADER_STORAGE_BUFFER, max(face_capacity, 1) * 8)
    chunk_buffer = GL.glGenBuffers(1)
    GL.glBindBuffer(GL.GL_SHADER_STORAGE_BUFFER, chunk_buffer)
    GL.glBufferData(GL.GL_SHADER_STORAGE_BUFFER, np.zeros(chunks * 4, np.uint32), GL.GL_DYNAMIC_DRAW)
    draw_buffer = GL.glGenBuffers(1)
    GL.glBindBuffer(GL.GL_DRAW_INDIRECT_BUFFER, draw_buffer)
    GL.glBufferData(GL.GL_DRAW_INDIRECT_BUFFER, np.zeros(chunks * 4, np.uint32), GL.GL_DYNAMIC_DRAW)
    GL.glBindBuffer(GL.GL_DRAW_INDIRECT_BUFFER, 0)

    GL.glActiveTexture(GL.GL_TEXTURE0)
    GL.glBindTexture(GL.GL_TEXTURE_3D, texture)
    GL.glBindBufferBase(GL.GL_SHADER_STORAGE_BUFFER, 0, face_buffer)
    GL.glBindBufferBase(GL.GL_SHADER_STORAGE_BUFFER, 1, chunk_buffer)
    GL.glBindBufferBase(GL.GL_SHADER_STORAGE_BUFFER, 2, draw_buffer)
    groups_x = size // 8
    groups_y = (layers + 3) // 4

    def set_mesh_uniforms(program):
        GL.glUseProgram(program)
        GL.glUniform1i(loc(program, "uVoxels"), 0)
        GL.glUniform3i(loc(program, "uDims"), size, layers, size)
        GL.glUniform1i(loc(program, "uChunkSize"), CHUNK_SIZE)
        GL.glUniform1i(loc(program, "uChunksX"), chunks_x)
        GL.glUniform1ui(loc(program, "uCapacity"), min(MAX_FACES, face_capacity))

    set_mesh_uniforms(count_program)
    GL.glDispatchCompute(groups_x, groups_x, groups_y)
    GL.glMemoryBarrier(GL.GL_SHADER_STORAGE_BARRIER_BIT)

    GL.glUseProgram(scan_program)
    GL.glUniform1ui(loc(scan_program, "uChunkCount"), chunks)
    GL.glUniform1ui(loc(scan_program, "uCapacity"), min(MAX_FACES, face_capacity))
    GL.glDispatchCompute(1, 1, 1)
    GL.glMemoryBarrier(GL.GL_SHADER_STORAGE_BARRIER_BIT)

    set_mesh_uniforms(emit_program)
    GL.glDispatchCompute(groups_x, groups_x, groups_y)
    GL.glMemoryBarrier(GL.GL_SHADER_STORAGE_BARRIER_BIT | GL.GL_COMMAND_BARRIER_BIT | GL.GL_BUFFER_UPDATE_BARRIER_BIT)

    total = int(read_buffer(chunk_buffer, 12, 4, np.uint32)[0])
    stored = min(total, face_capacity, MAX_FACES)
    faces = read_buffer(face_buffer, 0, stored * 8, np.uint32).reshape(-1, 2) if stored else np.zeros((0, 2), np.uint32)
    GL.glDeleteBuffers(1, [chunk_buffer])
    if keep:
        return total, faces, (face_buffer, draw_buffer)
    GL.glDeleteBuffers(2, [face_buffer, draw_buffer])
    return total, faces


def perspective(fov_deg, aspect, near, far):
    """gluPerspective, row-major."""
    f = 1.0 / np.tan(np.radians(fov_deg) / 2.0)
    return np.array([[f / aspect, 0, 0, 0],
                     [0, f, 0, 0],
                     [0, 0, (far + near) / (near - far), 2 * far * near / (near - far)],
                     [0, 0, -1, 0]], np.float32)


def look(yaw_deg, pitch_deg):
    """Camera rotation at the origin: yaw 0 looks along -Z, positive pitch looks up. Row-major."""
    yaw, pitch = np.radians(yaw_deg), np.radians(pitch_deg)
    forward = np.array([np.sin(yaw) * np.cos(pitch), np.sin(pitch), -np.cos(yaw) * np.cos(pitch)])
    right = np.cross(forward, [0.0, 1.0, 0.0])
    right /= np.linalg.norm(right)
    up = np.cross(right, forward)
    view = np.identity(4, np.float32)
    view[0, :3], view[1, :3], view[2, :3] = right, up, -forward
    return view


def render(s, size, layers, buffers, path, width, height, camera, yaw, pitch, fov, sky, colour):
    """
    CloudRenderer.drawClouds into an offscreen sky-coloured image: opaque pass, translucent accumulation, composite.
    The game copies the destination depth for the translucent pass; here the destination's depth texture is sampled
    directly, since the translucent pass draws into a separate framebuffer anyway.
    """
    face_buffer, draw_buffer = buffers
    chunks = (size // CHUNK_SIZE) ** 2
    draw = create_program("mesh.vsh", "mesh.fsh")
    shaders = [compile_shader(GL.GL_VERTEX_SHADER, "mesh.vsh", "TRANSLUCENT"),
               compile_shader(GL.GL_FRAGMENT_SHADER, "mesh.fsh", "TRANSLUCENT")]
    translucent = link(shaders, "mesh.vsh, mesh.fsh (TRANSLUCENT)")
    composite = create_program("fullscreen.vsh", "cloud_composite.fsh")
    vao = GL.glGenVertexArrays(1)

    def target(internal, fmt, kind):
        t = GL.glGenTextures(1)
        GL.glBindTexture(GL.GL_TEXTURE_2D, t)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_NEAREST)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_NEAREST)
        GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, internal, width, height, 0, fmt, kind, None)
        return t

    scene_colour = target(GL.GL_RGBA8, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE)
    scene_depth = target(GL.GL_DEPTH_COMPONENT32F, GL.GL_DEPTH_COMPONENT, GL.GL_FLOAT)
    accumulation = target(GL.GL_RGBA32F, GL.GL_RGBA, GL.GL_FLOAT)
    scene = GL.glGenFramebuffers(1)
    GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, scene)
    GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, scene_colour, 0)
    GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_DEPTH_ATTACHMENT, GL.GL_TEXTURE_2D, scene_depth, 0)
    cloud = GL.glGenFramebuffers(1)
    GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, cloud)
    GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, accumulation, 0)

    GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, scene)
    GL.glViewport(0, 0, width, height)
    GL.glClearColor(sky[0], sky[1], sky[2], 1.0)
    GL.glClearDepth(1.0)
    GL.glDepthMask(True)
    GL.glClear(GL.GL_COLOR_BUFFER_BIT | GL.GL_DEPTH_BUFFER_BIT)

    origin = -size * VOXEL_SIZE / 2.0
    far = size * VOXEL_SIZE * np.sqrt(2.0)  # CloudRenderer.getFarPlane
    projection = perspective(fov, width / float(height), 0.05, far)
    view = look(yaw, pitch)

    def set_draw_uniforms(program):
        GL.glUseProgram(program)
        GL.glUniformMatrix4fv(loc(program, "uProj"), 1, GL.GL_TRUE, projection)
        GL.glUniformMatrix4fv(loc(program, "uView"), 1, GL.GL_TRUE, view)
        GL.glUniform3f(loc(program, "uBoxMin"), origin - camera[0], s.base_y - camera[1], origin - camera[2])
        GL.glUniform1f(loc(program, "uVS"), VOXEL_SIZE)
        GL.glUniform1f(loc(program, "uFieldHeight"), layers)
        GL.glUniform3f(loc(program, "uColour"), *colour)
        GL.glUniform1i(loc(program, "uSceneDepth"), 0)

    GL.glEnable(GL.GL_DEPTH_TEST)
    GL.glDepthFunc(GL.GL_LEQUAL)
    GL.glDisable(GL.GL_BLEND)
    GL.glEnable(GL.GL_CULL_FACE)
    GL.glCullFace(GL.GL_BACK)
    set_draw_uniforms(draw)
    GL.glBindBufferBase(GL.GL_SHADER_STORAGE_BUFFER, 0, face_buffer)
    GL.glBindBuffer(GL.GL_DRAW_INDIRECT_BUFFER, draw_buffer)
    GL.glBindVertexArray(vao)
    GL.glUniform1i(loc(draw, "uTranslucentPass"), 0)
    GL.glMultiDrawArraysIndirect(GL.GL_TRIANGLES, None, chunks, 0)

    GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, cloud)
    GL.glDisable(GL.GL_DEPTH_TEST)
    GL.glDepthMask(False)
    GL.glClearBufferfv(GL.GL_COLOR, 0, np.zeros(4, np.float32))
    GL.glEnable(GL.GL_BLEND)
    GL.glBlendEquationSeparate(GL.GL_FUNC_ADD, GL.GL_FUNC_ADD)
    GL.glBlendFuncSeparate(GL.GL_ONE, GL.GL_ONE, GL.GL_ONE, GL.GL_ONE)
    set_draw_uniforms(translucent)
    GL.glActiveTexture(GL.GL_TEXTURE0)
    GL.glBindTexture(GL.GL_TEXTURE_2D, scene_depth)
    GL.glUniform1i(loc(translucent, "uTranslucentPass"), 1)
    GL.glMultiDrawArraysIndirect(GL.GL_TRIANGLES, None, chunks, 0)

    GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, scene)
    GL.glDisable(GL.GL_CULL_FACE)
    GL.glBlendFuncSeparate(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA, GL.GL_ONE, GL.GL_ONE_MINUS_SRC_ALPHA)
    GL.glUseProgram(composite)
    GL.glUniform1i(loc(composite, "uAccumulation"), 0)
    GL.glUniform3f(loc(composite, "uColour"), *colour)
    GL.glUniform2i(loc(composite, "uViewportOrigin"), 0, 0)
    GL.glBindTexture(GL.GL_TEXTURE_2D, accumulation)
    GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)

    GL.glPixelStorei(GL.GL_PACK_ALIGNMENT, 1)
    pixels = GL.glReadPixels(0, 0, width, height, GL.GL_RGB, GL.GL_UNSIGNED_BYTE)
    image = np.frombuffer(bytes(pixels), np.uint8).reshape(height, width, 3)[::-1]
    from PIL import Image
    Image.fromarray(image).save(path)


def count_faces(texture, size, layers):
    """Count pass + scan only, to size the face buffer for the real run."""
    total, _ = mesh(texture, size, layers, 0)
    return total


def report(total, faces, size, layers):
    print("faces: %d (%s the in-game capacity of %d)" % (total, "OVER" if total > MAX_FACES else "within", MAX_FACES))
    if size != FIELD_SIZE:
        scale = (FIELD_SIZE / float(size)) ** 2
        print("  scaled to the %d x %d field: ~%d" % (FIELD_SIZE, FIELD_SIZE, int(total * scale)))
    if len(faces) == 0:
        return
    if len(faces) < total:
        print("  breakdown of the first %d faces only (the rest are dropped in game too):" % len(faces))
    direction = faces[:, 1] & 7
    alpha = (faces[:, 1] >> 8) & 0xFF
    opaque = alpha == 255
    print("  opaque: %d, translucent: %d" % (opaque.sum(), (~opaque).sum()))
    for d, name in enumerate(DIRECTIONS):
        sel = direction == d
        print("  %s: %d (opaque %d)" % (name, sel.sum(), (sel & opaque).sum()))
    y = faces[:, 0] >> 24
    per_layer = np.bincount(y, minlength=layers)
    print("  faces per voxel layer (y): min %d, max %d, mean %.0f" % (per_layer.min(), per_layer.max(), per_layer.mean()))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("settings", nargs="?", help="*.clouds.txt preset or cloudedhorizons.cfg")
    parser.add_argument("--size", type=int, default=FIELD_SIZE,
                        help="horizontal field size in voxels, rounded down to whole %d-voxel chunks "
                             "(default %d, the in-game size)" % (CHUNK_SIZE, FIELD_SIZE))
    parser.add_argument("--set", action="append", default=[], metavar="KEY=VALUE", help="override a preset key")
    parser.add_argument("--evolve", type=float, default=0.0, help="noise time phase (uEvolve), default 0")
    parser.add_argument("--screenshot", metavar="PNG", help="also draw the mesh and save the image")
    parser.add_argument("--resolution", default="1920x1080", help="screenshot size, default 1920x1080")
    parser.add_argument("--camera", default="0,70,0", help="camera world position x,y,z, default 0,70,0")
    parser.add_argument("--yaw", type=float, default=0.0, help="degrees, 0 looks along -Z")
    parser.add_argument("--pitch", type=float, default=15.0, help="degrees, positive looks up, default 15")
    parser.add_argument("--fov", type=float, default=70.0, help="vertical field of view, default 70")
    args = parser.parse_args()

    s = Settings()
    if args.settings:
        with open(args.settings, encoding="utf-8") as f:
            text = f.read()
        (load_cfg if args.settings.endswith(".cfg") else load_preset)(text, s)
    for item in args.set:
        key, value = item.split("=", 1)
        s.set(key, value)

    create_context()
    print("renderer: %s, %s" % (GL.glGetString(GL.GL_RENDERER).decode(), GL.glGetString(GL.GL_VERSION).decode()))
    size = min(args.size, GL.glGetIntegerv(GL.GL_MAX_3D_TEXTURE_SIZE)) // CHUNK_SIZE * CHUNK_SIZE
    layers = max(1, min(MAX_LAYERS, s.field_height))
    print("field: %d x %d x %d voxels, cutoff %g, softness %g, edgeFade %g, %d noise layers"
          % (size, layers, size, s.cutoff, s.softness, s.edge_fade, len(s.layers)))

    t = time.time()
    texture = generate(s, size, layers, args.evolve)
    print("generate: %.2f s" % (time.time() - t))
    t = time.time()
    total = count_faces(texture, size, layers)
    total, faces, buffers = mesh(texture, size, layers, min(total, MAX_FACES), keep=True)
    print("mesh (count pass + full mesh): %.2f s" % (time.time() - t))
    report(total, faces, size, layers)

    if args.screenshot:
        t = time.time()
        width, height = (int(v) for v in args.resolution.lower().split("x"))
        camera = [float(v) for v in args.camera.split(",")]
        # Roughly a clear daytime sky; clouds untinted (getCloudColour at noon is about white).
        render(s, size, layers, buffers, args.screenshot, width, height, camera, args.yaw, args.pitch, args.fov,
               sky=(0.47, 0.65, 1.0), colour=(1.0, 1.0, 1.0))
        print("screenshot: %s (%.2f s)" % (args.screenshot, time.time() - t))
    GL.glDeleteBuffers(2, list(buffers))


if __name__ == "__main__":
    sys.exit(main())
