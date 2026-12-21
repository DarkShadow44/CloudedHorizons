package com.cloudedhorizons.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL43;

import org.apache.commons.io.IOUtils;

/** Compiles and links the shader programs from {@code assets/cloudedhorizons/shaders}. */
final class Shaders {

    private Shaders() {}

    /**
     * Links a program from one or more compute shader objects. Extra shaders hold shared functions (e.g. noise.glsl)
     * that the main one declares as prototypes.
     */
    static int createComputeProgram(String... names) {
        return createComputeProgramWithDefines("", names);
    }

    /** Like {@link #createComputeProgram}, with {@code defines} (e.g. {@code "#define SIZE 256\n"}) after #version. */
    static int createComputeProgramWithDefines(String defines, String... names) {
        int[] shaders = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            shaders[i] = compileShader(GL43.GL_COMPUTE_SHADER, names[i], defines);
        }
        return link(String.join(", ", names), shaders);
    }

    static int createProgram(String vertexName, String fragmentName) {
        int vertex = compileShader(GL20.GL_VERTEX_SHADER, vertexName, "");
        int fragment = compileShader(GL20.GL_FRAGMENT_SHADER, fragmentName, "");
        return link(vertexName + ", " + fragmentName, vertex, fragment);
    }

    private static int link(String names, int... shaders) {
        int program = GL20.glCreateProgram();
        for (int shader : shaders) {
            GL20.glAttachShader(program, shader);
        }
        GL20.glLinkProgram(program);
        for (int shader : shaders) {
            GL20.glDeleteShader(shader);
        }
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Link failed (" + names + "): " + GL20.glGetProgramInfoLog(program, 8192));
        }
        return program;
    }

    private static int compileShader(int type, String name, String defines) {
        int shader = GL20.glCreateShader(type);
        String source = readShader(name);
        // The #version line must stay first.
        int afterVersion = source.indexOf('\n') + 1;
        GL20.glShaderSource(shader, source.substring(0, afterVersion) + defines + source.substring(afterVersion));
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Compile failed (" + name + "): " + GL20.glGetShaderInfoLog(shader, 8192));
        }
        return shader;
    }

    private static String readShader(String name) {
        String path = "/assets/cloudedhorizons/shaders/" + name;
        try (InputStream in = Shaders.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing shader " + path);
            }
            return IOUtils.toString(in, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read shader " + path, e);
        }
    }
}
