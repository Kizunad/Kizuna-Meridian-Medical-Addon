package dev.kizuna.meridian.medical.clienttest;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

/** 录像截帧。 */
final class ClientFrames {
    private static final int WIDTH = 960;
    private static final int TALL = 540;

    private ClientFrames() {
    }

    /** 和 Story 的录像截帧一个做法：按指定尺寸重画一遍当前画面再存图，世界不多走一刻。 */
    static void capture(Minecraft client, Path path) {
        var renderer = client.gameRenderer;
        var window = client.getWindow();
        int shownWidth = window.getWidth();
        int shownHeight = window.getHeight();
        var target = renderer.mainRenderTarget();
        try {
            window.setWidth(WIDTH);
            window.setHeight(TALL);
            target.resize(WIDTH, TALL);
            renderer.update(DeltaTracker.ONE);
            renderer.extract(DeltaTracker.ONE, true /* renderLevel */);
            renderer.render(DeltaTracker.ONE, true /* renderLevel */);
            RenderSystem.getDevice().createCommandEncoder().submit();
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    image.writeToFile(path);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
        } finally {
            window.setWidth(shownWidth);
            window.setHeight(shownHeight);
            target.resize(shownWidth, shownHeight);
        }
    }
}
