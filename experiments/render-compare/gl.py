# Minimal surfaceless EGL + GL 4.3 core via ctypes (Mesa llvmpipe).
import ctypes as C

egl = C.CDLL("libEGL.so.1")
egl.eglGetProcAddress.restype = C.c_void_p
egl.eglGetProcAddress.argtypes = [C.c_char_p]
egl.eglGetPlatformDisplay.restype = C.c_void_p
egl.eglGetPlatformDisplay.argtypes = [C.c_uint, C.c_void_p, C.c_void_p]
egl.eglInitialize.argtypes = [C.c_void_p, C.c_void_p, C.c_void_p]
egl.eglBindAPI.argtypes = [C.c_uint]
egl.eglChooseConfig.argtypes = [C.c_void_p, C.c_void_p, C.c_void_p, C.c_int, C.c_void_p]
egl.eglCreateContext.restype = C.c_void_p
egl.eglCreateContext.argtypes = [C.c_void_p, C.c_void_p, C.c_void_p, C.c_void_p]
egl.eglMakeCurrent.argtypes = [C.c_void_p, C.c_void_p, C.c_void_p, C.c_void_p]

dpy = egl.eglGetPlatformDisplay(0x31DD, None, None)  # EGL_PLATFORM_SURFACELESS_MESA
assert dpy and egl.eglInitialize(dpy, None, None)
egl.eglBindAPI(0x30A2)  # EGL_OPENGL_API
cfg = C.c_void_p(); n = C.c_int()
attrs = (C.c_int * 3)(0x3040, 0x0008, 0x3038)  # EGL_RENDERABLE_TYPE = EGL_OPENGL_BIT
egl.eglChooseConfig(dpy, attrs, C.byref(cfg), 1, C.byref(n))
ctx_attrs = (C.c_int * 7)(0x3098, 4, 0x30FB, 3, 0x30FD, 1, 0x3038)  # major 4, minor 3, core profile
ctx = egl.eglCreateContext(dpy, cfg, None, ctx_attrs)
assert ctx, "no context"
assert egl.eglMakeCurrent(dpy, None, None, ctx)

def fn(name, res, *args):
    p = egl.eglGetProcAddress(name.encode())
    assert p, name
    return C.CFUNCTYPE(res, *args)(p)

u, i, f, vp = C.c_uint, C.c_int, C.c_float, C.c_void_p
glCreateShader = fn("glCreateShader", u, u)
glShaderSource = fn("glShaderSource", None, u, i, C.POINTER(C.c_char_p), vp)
glCompileShader = fn("glCompileShader", None, u)
glGetShaderiv = fn("glGetShaderiv", None, u, u, C.POINTER(i))
glGetShaderInfoLog = fn("glGetShaderInfoLog", None, u, i, vp, C.c_char_p)
glCreateProgram = fn("glCreateProgram", u)
glAttachShader = fn("glAttachShader", None, u, u)
glLinkProgram = fn("glLinkProgram", None, u)
glGetProgramiv = fn("glGetProgramiv", None, u, u, C.POINTER(i))
glGetProgramInfoLog = fn("glGetProgramInfoLog", None, u, i, vp, C.c_char_p)
glUseProgram = fn("glUseProgram", None, u)
glGetUniformLocation = fn("glGetUniformLocation", i, u, C.c_char_p)
glUniform1f = fn("glUniform1f", None, i, f)
glUniform1i = fn("glUniform1i", None, i, i)
glUniform2i = fn("glUniform2i", None, i, i, i)
glUniform2f = fn("glUniform2f", None, i, f, f)
glUniform3f = fn("glUniform3f", None, i, f, f, f)
glGenTextures = fn("glGenTextures", None, i, C.POINTER(u))
glBindTexture = fn("glBindTexture", None, u, u)
glTexStorage2D = fn("glTexStorage2D", None, u, i, u, i, i)
glTexStorage3D = fn("glTexStorage3D", None, u, i, u, i, i, i)
glTexSubImage2D = fn("glTexSubImage2D", None, u, i, i, i, i, i, u, u, vp)
glBindImageTexture = fn("glBindImageTexture", None, u, u, i, C.c_ubyte, i, u, u)
glGenBuffers = fn("glGenBuffers", None, i, C.POINTER(u))
glBindBuffer = fn("glBindBuffer", None, u, u)
glBufferData = fn("glBufferData", None, u, C.c_ssize_t, vp, u)
glBindBufferBase = fn("glBindBufferBase", None, u, u, u)
glDispatchCompute = fn("glDispatchCompute", None, u, u, u)
glMemoryBarrier = fn("glMemoryBarrier", None, u)
glGetTexImage = fn("glGetTexImage", None, u, i, u, u, vp)
glPixelStorei = fn("glPixelStorei", None, u, i)
glFinish = fn("glFinish", None)
glGetString = fn("glGetString", C.c_char_p, u)

COMPUTE = 0x91B9
TEX2D, TEX3D = 0x0DE1, 0x806F
R16F, R8, R32UI = 0x822D, 0x8229, 0x8236
SSBO = 0x90D2

def shader(path, defines=""):
    src = open(path).read()
    k = src.index("\n") + 1
    src = (src[:k] + defines + src[k:]).encode()
    s = glCreateShader(COMPUTE)
    arr = (C.c_char_p * 1)(src)
    glShaderSource(s, 1, arr, None)
    glCompileShader(s)
    ok = i()
    glGetShaderiv(s, 0x8B81, C.byref(ok))
    if not ok.value:
        log = C.create_string_buffer(20000)
        glGetShaderInfoLog(s, 20000, None, log)
        raise RuntimeError(path + "\n" + log.value.decode())
    return s

def program(*paths, defines=""):
    p = glCreateProgram()
    for path in paths:
        glAttachShader(p, shader(path, defines))
    glLinkProgram(p)
    ok = i()
    glGetProgramiv(p, 0x8B82, C.byref(ok))
    if not ok.value:
        log = C.create_string_buffer(20000)
        glGetProgramInfoLog(p, 20000, None, log)
        raise RuntimeError(log.value.decode())
    return p

def tex(target):
    t = u(); glGenTextures(1, C.byref(t)); glBindTexture(target, t.value); return t.value

def buf(data):
    b = u(); glGenBuffers(1, C.byref(b)); glBindBuffer(SSBO, b.value)
    glBufferData(SSBO, len(data), data, 0x88E4)
    return b.value

class Prog:
    def __init__(self, p): self.p = p
    def __getattr__(self, name):
        loc = glGetUniformLocation(self.p, name.encode())
        return loc

glGenFramebuffers = fn("glGenFramebuffers", None, i, C.POINTER(u))
glBindFramebuffer = fn("glBindFramebuffer", None, u, u)
glGenRenderbuffers = fn("glGenRenderbuffers", None, i, C.POINTER(u))
glBindRenderbuffer = fn("glBindRenderbuffer", None, u, u)
glRenderbufferStorage = fn("glRenderbufferStorage", None, u, u, i, i)
glFramebufferRenderbuffer = fn("glFramebufferRenderbuffer", None, u, u, u, u)
glViewport = fn("glViewport", None, i, i, i, i)
glClearColor = fn("glClearColor", None, f, f, f, f)
glClear = fn("glClear", None, u)
glEnable = fn("glEnable", None, u)
glDepthFunc = fn("glDepthFunc", None, u)
glGenVertexArrays = fn("glGenVertexArrays", None, i, C.POINTER(u))
glBindVertexArray = fn("glBindVertexArray", None, u)
glVertexAttribIPointer = fn("glVertexAttribIPointer", None, u, i, u, i, vp)
glEnableVertexAttribArray = fn("glEnableVertexAttribArray", None, u)
glVertexAttribDivisor = fn("glVertexAttribDivisor", None, u, u)
glDrawArrays = fn("glDrawArrays", None, u, i, i)
glReadPixels = fn("glReadPixels", None, i, i, i, i, u, u, vp)
glUniformMatrix4fv = fn("glUniformMatrix4fv", None, i, i, C.c_ubyte, vp)
glUniform3i = fn("glUniform3i", None, i, i, i, i)
glCheckFramebufferStatus = fn("glCheckFramebufferStatus", u, u)

def shader_typed(path, kind):
    src = open(path).read().encode()
    s = glCreateShader(kind)
    arr = (C.c_char_p * 1)(src)
    glShaderSource(s, 1, arr, None)
    glCompileShader(s)
    ok = i()
    glGetShaderiv(s, 0x8B81, C.byref(ok))
    if not ok.value:
        log = C.create_string_buffer(20000)
        glGetShaderInfoLog(s, 20000, None, log)
        raise RuntimeError(path + "\n" + log.value.decode())
    return s

def program_vf(vs, fs):
    p = glCreateProgram()
    glAttachShader(p, shader_typed(vs, 0x8B31)); glAttachShader(p, shader_typed(fs, 0x8B30))
    glLinkProgram(p)
    ok = i()
    glGetProgramiv(p, 0x8B82, C.byref(ok))
    if not ok.value:
        log = C.create_string_buffer(20000)
        glGetProgramInfoLog(p, 20000, None, log)
        raise RuntimeError(log.value.decode())
    return p
