package com.alexmcclellan.betapt.render;

import com.alexmcclellan.betapt.BetaPT;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL43;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Loads a compute shader from the mod jar and links it into a program. */
public final class ShaderUtil {
    private ShaderUtil() {}

    /** Returns a program id, or 0 if compiling or linking failed (errors go to latest.log). */
    public static int loadCompute(String name) {
        String source;
        try (InputStream in = ShaderUtil.class.getResourceAsStream("/assets/betapt/shaders/" + name)) {
            if (in == null) throw new IOException("missing shader " + name);
            source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            BetaPT.LOGGER.error("Could not read shader {}", name, e);
            return 0;
        }

        int shader = GL20.glCreateShader(GL43.GL_COMPUTE_SHADER);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            BetaPT.LOGGER.error("Shader {} failed to compile:\n{}", name, GL20.glGetShaderInfoLog(shader, 8192));
            GL20.glDeleteShader(shader);
            return 0;
        }
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, shader);
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(shader);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            BetaPT.LOGGER.error("Shader {} failed to link:\n{}", name, GL20.glGetProgramInfoLog(program, 8192));
            GL20.glDeleteProgram(program);
            return 0;
        }
        BetaPT.LOGGER.info("Loaded shader {}", name);
        return program;
    }
}
