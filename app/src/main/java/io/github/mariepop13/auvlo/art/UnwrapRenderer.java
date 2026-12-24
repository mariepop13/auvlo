// Adapted for Skydroid from nOS setup. Copyright 2026 Fun Limited Liability Company.
// SPDX-License-Identifier: Apache-2.0
package io.github.mariepop13.auvlo.art;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import java.util.function.Consumer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

import static android.opengl.GLES30.*;
import static io.github.mariepop13.auvlo.art.SetupGl.*;
import static io.github.mariepop13.auvlo.art.UnwrapMotion.ease;
import io.github.mariepop13.auvlo.R;
import io.github.mariepop13.auvlo.art.SkyView.Scene;

/** The GL thread owns the meshes and programs. No bitmap reads, buffer uploads or mesh creation during a drag. */
final class UnwrapRenderer implements GLSurfaceView.Renderer {
    private final Resources resources;
    private final UnwrapMotion motion;
    private final UnwrapMotion.Frame frame = new UnwrapMotion.Frame();
    private final Consumer<String> failed;
    private int model, screen, object, rotation, part, tear, body, face, illumination;
    private int quad, viewport, rect, pulse, floorLight, dotColor;
    private int width, height;
    private final int mascot;
    private int sprite, spriteViewport, spriteRect, spritePose, spriteOpacity, spriteTexture, printTexture;
    private static final String SPRITE = """
        #version 300 es
        precision highp float;
        in vec2 uv;
        uniform sampler2D textureMap;
        uniform vec2 pose;
        uniform float opacity;
        out vec4 color;
        void main() {
            vec2 xy = mat2(pose.x, -pose.y, pose.y, pose.x) * uv;
            if (max(abs(xy.x), abs(xy.y)) > 1.) discard;
            vec4 sampleColor = texture(textureMap, xy * .5 + .5);
            if (sampleColor.a <= 1./255.) discard;
            // Attenuate the weakest filtered edge samples without unpremultiplying RGB.
            color = sampleColor * (opacity * smoothstep(1./255., 4./255., sampleColor.a));
        }
        """;
    private Geometry bag, ribbon, cursor, knot, tile;
    private final Scene scene;
    // The UI advances the orbit under the same lock as the character. GL draws a snapshot.
    final AppOrbit orbit;
    private final UnwrapMotion.ObjectPose[] tiles;
    private int effects, cell;
    private float size, age, speed;
    volatile boolean live;

    UnwrapRenderer(Resources resources, UnwrapMotion motion, Scene scene, Consumer<String> failed) {
        this(resources, motion, scene, 0, failed);
    }

    UnwrapRenderer(Resources resources, UnwrapMotion motion, Scene scene, int mascot, Consumer<String> failed) {
        this.resources = resources;
        this.scene = scene;
        this.mascot = mascot;
        this.motion = motion;
        this.failed = failed;
        orbit = scene == Scene.ACCESS ? new AppOrbit() : null;
        tiles = new UnwrapMotion.ObjectPose[orbit == null ? 0 : AppOrbit.COUNT];
        for (int i = 0; i < tiles.length; i++) tiles[i] = new UnwrapMotion.ObjectPose();
    }

    @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        try {
            model = program(UnwrapShaders.VERTEX, UnwrapShaders.FRAGMENT);
            screen = glGetUniformLocation(model, "screen");
            object = glGetUniformLocation(model, "object");
            rotation = glGetUniformLocation(model, "rotation");
            part = glGetUniformLocation(model, "part");
            tear = glGetUniformLocation(model, "tear");
            body = glGetUniformLocation(model, "body");
            face = glGetUniformLocation(model, "face");
            illumination = glGetUniformLocation(model, "illumination");
            effects = glGetUniformLocation(model, "scene");
            quad = program(UnwrapShaders.QUAD, UnwrapShaders.OVERLAY);
            viewport = glGetUniformLocation(quad, "screen");
            rect = glGetUniformLocation(quad, "rect");
            pulse = glGetUniformLocation(quad, "pulse");
            floorLight = glGetUniformLocation(quad, "floorLight");
            dotColor = glGetUniformLocation(quad, "dotColor");
            boolean needsFoil;
            synchronized (motion) { needsFoil = motion.needsFoil(); }
            bag = ribbon = null;
            if (needsFoil && mascot == 0) {
                bag = new Geometry(UnwrapMesh.pouch(false));
                ribbon = new Geometry(UnwrapMesh.pouch(true));
                glUseProgram(model);
                glUniform3f(glGetUniformLocation(model, "stamp"),
                    UnwrapMesh.MARK_X, UnwrapMesh.MARK_Y, UnwrapMesh.MARK_SIZE);
                Bitmap mask = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
                Drawable mark = resources.getDrawable(R.drawable.fun_mark, null);
                mark.setBounds(0, 0, mask.getWidth(), mask.getHeight());
                mark.draw(new Canvas(mask));
                uploadPrint(mask);
            }
            if (mascot == 0) {
                cursor = new Geometry(UnwrapMesh.cursor());
            } else {
                sprite = program(UnwrapShaders.QUAD, SPRITE);
                spriteViewport = glGetUniformLocation(sprite, "screen");
                spriteRect = glGetUniformLocation(sprite, "rect");
                spritePose = glGetUniformLocation(sprite, "pose");
                spriteOpacity = glGetUniformLocation(sprite, "opacity");
                glUseProgram(sprite);
                glUniform1i(glGetUniformLocation(sprite, "textureMap"), 0);
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inScaled = false;
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap image = BitmapFactory.decodeResource(resources, mascot, options);
                if (image == null) throw new IllegalStateException("Cannot decode Auvlo artwork");
                glActiveTexture(GL_TEXTURE0);
                spriteTexture = uploadTexture(image);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                glBindTexture(GL_TEXTURE_2D, printTexture);
            }
            if (scene == Scene.SIGN_IN) knot = new Geometry(UnwrapMesh.knot());
            if (orbit != null) {
                cell = glGetUniformLocation(model, "cell");
                tile = new Geometry(UnwrapMesh.tile());
                uploadPrint(AppTiles.atlas());
            }
            int backdrop = scene == Scene.HOME ? resources.getColor(R.color.auvlo_home_background, null) : 0;
            glClearColor(((backdrop >> 16) & 255) / 255f, ((backdrop >> 8) & 255) / 255f,
                (backdrop & 255) / 255f, 1);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        } catch (IllegalStateException e) {
            model = 0;
            failed.accept(e.getMessage());
        }
    }

    // Only one print per scene, either the satin mask or the atlas of app icons.
    private void uploadPrint(Bitmap print) {
        printTexture = uploadTexture(print);
    }

    private int uploadTexture(Bitmap print) {
        int[] name = new int[1];
        glGenTextures(1, name, 0);
        glBindTexture(GL_TEXTURE_2D, name[0]);
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, print, 0);
        print.recycle();
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        return name[0];
    }

    @Override public void onSurfaceChanged(GL10 gl, int w, int h) {
        width = w; height = h;
        glViewport(0, 0, w, h);
        size = Math.min(w, h);
        synchronized (motion) {
            motion.resize(w, h);
            switch (scene) {
                case SIGN_IN -> motion.layout(h*.50f, size*.72f);
                case ACCESS -> {
                    motion.layout(h*.5f, size*.342f);
                    orbit.resize(w, h);
                    orbit.advance(0, android.animation.ValueAnimator.areAnimatorsEnabled());
                }
                case HOME -> motion.layout(h*.5f, size*.69f);
                case WELCOME -> { /* Layout follows the measured greeting. */ }
            }
        }
    }

    @Override public void onDrawFrame(GL10 gl) {
        if (model == 0) return;
        synchronized (motion) {
            motion.sample(frame);
            if (orbit != null) orbit.sample(tiles);
            age = motion.age();
            speed = motion.angularSpeed();
        }
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        UnwrapMotion.ObjectPose pouch = frame.bag, character = frame.cursor;
        if (scene == Scene.HOME) {
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            float halfExtent = mascot != 0 ? size * .5f : size;
            overlay(width*.5f, height*.5f, halfExtent, halfExtent, mascot != 0 ? (live ? -6 : -5) : (live ? -4 : -3));
        }
        if (frame.glow > 0) {
            float pool = Math.min(width * .54f, height * .41f);
            overlay(width * .5f, frame.floor, pool, pool * .174f, -1 - frame.contact);
        }
        if (mascot != 0 && scene == Scene.WELCOME && pouch.radius > 0) {
            // The renderer consumes visual time only; the click gate lives in SkyView.
            float release = frame.welcomePour;
            float radius = pouch.radius * 2.05f;
            overlay(pouch.x, pouch.y, radius, radius, -7.f - release);
        }
        glEnable(GL_DEPTH_TEST);
        glUseProgram(model);
        glUniform3f(screen, width, height, frame.focal);
        glUniform4f(tear, frame.tip, frame.side, frame.strip, frame.mouth);
        if (pouch.radius > 0 && bag != null) {
            // Only a torn bag can show the uncoated inside of a sheet.
            if (frame.cut == 0) glEnable(GL_CULL_FACE);
            draw(bag, pouch, 0);
            if (frame.strip < 1) draw(ribbon, pouch, 1);
        } else if (bag != null) {
            bag.release();
            ribbon.release();
            bag = ribbon = null;
        }
        if (character.radius > 0) {
            glUniform1f(illumination, frame.light);
            glEnable(GL_CULL_FACE);
            if (scene == Scene.SIGN_IN) {
                float exposure = .68f * (ease(.26f,.335f,age) - ease(.335f,.412f,age))
                    + ease(.38f,.515f,age) - .21f * (ease(.50f,.55f,age) - ease(.55f,.645f,age));
                float spin = 6.283f * ease(0,.9f,age) + .115f*(float)Math.sin(age*1.6f) - .03f*speed;
                glUniform2f(effects, exposure, spin);
                frame.lookY += .265f * ease(.12f,.39f,age);
                frame.lookX -= .055f * ease(.12f,.39f,age);
            } else if (orbit != null) {
                for (int i = 0; i < tiles.length; i++) {
                    if (tiles[i].radius < 1) continue;
                    glUniform2f(cell, i % 4, i / 4);
                    draw(tile, tiles[i], 4);
                }
            }
            glUniform3f(body, frame.squash, frame.taper, frame.bend);
            glUniform4f(face, frame.eyes, frame.rightEye, frame.lookX, frame.lookY);
            if (scene == Scene.SIGN_IN) {
                draw(knot, character, 3);
                glEnable(GL_BLEND);
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            }
            if (mascot == 0) draw(cursor, character, 2);
            glDisable(GL_BLEND);
        }
        glDisable(GL_CULL_FACE);
        glBindVertexArray(0);
        glDisable(GL_DEPTH_TEST);
        // Use the same sampled pouch/landing pose. Only the character artwork differs.
        if (mascot != 0 && character.radius > 0) drawMascot(character);
        if (frame.dotRadius > 0) {
            float size = frame.dotRadius * 6.6f;   // the dot in its inner half, its ripple out to the edge (OVERLAY)
            overlay(frame.dotX, frame.dotY, size, size, frame.pulse);
        }
    }

    private void draw(Geometry mesh, UnwrapMotion.ObjectPose pose, int piece) {
        glUniform4f(object, pose.x, pose.y, pose.radius, pose.z);
        glUniformMatrix3fv(rotation, 1, false, pose.rotation, 0);
        glUniform1i(part, piece);
        mesh.draw();
    }

    private void drawMascot(UnwrapMotion.ObjectPose pose) {
        float distance = Math.max(.25f, 1.f - pose.z / frame.focal);
        float radius = pose.radius / distance * 1.24f;
        float squash = Math.max(.74f, Math.min(1.16f, frame.squash));
        glUseProgram(sprite);
        glUniform2f(spriteViewport, width, height);
        glUniform4f(spriteRect, pose.x, pose.y, radius / squash, radius * squash);
        glUniform2f(spritePose, (float) Math.cos(pose.roll), (float) Math.sin(pose.roll));
        glUniform1f(spriteOpacity, scene == Scene.WELCOME ? ease(.07f, .47f, frame.welcomePour) : 1.f);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, spriteTexture);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA); // Android's bitmap pixels are premultiplied.
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glBindTexture(GL_TEXTURE_2D, printTexture);
    }

    private void overlay(float x, float y, float w, float h, float phase) {
        glEnable(GL_BLEND);
        glUseProgram(quad);
        glUniform2f(viewport, width, height);
        glUniform4f(rect, x, y, w, h);
        glUniform1f(pulse, phase);
        int c = SetupTokens.COLOR_TEAR_DOT;
        glUniform3f(dotColor, ((c >> 16) & 0xff) / 255f, ((c >> 8) & 0xff) / 255f, (c & 0xff) / 255f);
        if (phase < 0) {
            float spread = frame.cursor.radius / (float) Math.sqrt(Math.max(.5f, frame.squash));
            if (phase <= -7.f) glUniform3f(floorLight, frame.bubbleTap, frame.bubblePress, frame.bubbleEarlierTap);
            else glUniform3f(floorLight, frame.glow, (frame.cursor.x - x) / w, w / Math.max(1, spread));
        }
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisable(GL_BLEND);
    }
}
