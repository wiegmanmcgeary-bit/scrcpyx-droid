package com.anonymous.scrcpyx.core.decoder;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class VideoDecoder {
    private static final String MIME_TYPE = "video/avc";
    private static final long BUFFER_WAIT_MS = 4;

    private MediaCodec codec;
    private Thread outputThread;
    private Size outputSize;
    private Consumer<Size> onOutputSize;
    private RuntimeException outputFailure;

    public synchronized void decodeSample(byte[] data, int offset, int size, long presentationTimeUs, int flags) {
        if (outputFailure != null) {
            throw outputFailure;
        }
        MediaCodec current = codec;
        while (current != null && current == codec && !Thread.currentThread().isInterrupted()) {
            int index = current.dequeueInputBuffer(0);
            if (index >= 0) {
                ByteBuffer buffer = current.getInputBuffer(index);
                if (buffer != null) {
                    buffer.put(data, offset, size);
                    current.queueInputBuffer(index, 0, size, presentationTimeUs, flags);
                }
                return;
            }
            try {
                // Release the lock so the output thread can drain the codec.
                wait(BUFFER_WAIT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public void configure(Surface surface, int width, int height, ByteBuffer csd0, ByteBuffer csd1) {
        configure(surface, width, height, csd0, csd1, null, null);
    }

    public synchronized void configure(Surface surface, int width, int height, ByteBuffer csd0,
                                       ByteBuffer csd1, Consumer<Size> sizeListener, Runnable firstFrameRendered) {
        releaseCodec();
        MediaFormat format = MediaFormat.createVideoFormat(MIME_TYPE, width, height);
        format.setByteBuffer("csd-0", csd0.duplicate());
        format.setByteBuffer("csd-1", csd1.duplicate());

        MediaCodec replacement;
        try {
            replacement = MediaCodec.createDecoderByType(MIME_TYPE);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create the video decoder", e);
        }
        try {
            replacement.configure(format, surface, null, 0);
            if (firstFrameRendered != null) {
                AtomicBoolean reported = new AtomicBoolean();
                replacement.setOnFrameRenderedListener((renderingCodec, pts, timestamp) -> {
                    synchronized (VideoDecoder.this) {
                        if (renderingCodec != codec || !reported.compareAndSet(false, true)) {
                            return;
                        }
                    }
                    firstFrameRendered.run();
                }, new Handler(Looper.getMainLooper()));
            }
            replacement.start();
        } catch (RuntimeException e) {
            replacement.release();
            throw e;
        }
        codec = replacement;
        onOutputSize = sizeListener;
        notifyAll();
    }

    public synchronized void getVideoSize(int[] size) {
        if (outputSize != null) {
            size[0] = outputSize.getWidth();
            size[1] = outputSize.getHeight();
        }
    }

    public synchronized void start(AtomicInteger signal) {
        if (outputThread == null) {
            outputThread = new Thread(() -> drainOutput(signal), "Scrcpy video output");
            outputThread.start();
        }
    }

    public synchronized void stop() {
        if (outputThread != null) {
            outputThread.interrupt();
            outputThread = null;
        }
        releaseCodec();
        notifyAll();
    }

    private void releaseCodec() {
        if (codec != null) {
            codec.release();
            codec = null;
        }
        outputSize = null;
        onOutputSize = null;
        outputFailure = null;
    }

    private void drainOutput(AtomicInteger signal) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (true) {
                Consumer<Size> listener = null;
                Size size = null;
                synchronized (this) {
                    if (Thread.currentThread() != outputThread) {
                        return;
                    }
                    try {
                        int index = codec == null ? MediaCodec.INFO_TRY_AGAIN_LATER : codec.dequeueOutputBuffer(info, 0);
                        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            size = readSize(codec.getOutputFormat());
                            outputSize = size;
                            signal.incrementAndGet();
                            listener = onOutputSize;
                        } else if (index >= 0) {
                            codec.releaseOutputBuffer(index, true);
                            notifyAll();
                        } else {
                            wait(BUFFER_WAIT_MS);
                        }
                    } catch (IllegalStateException e) {
                        outputFailure = e;
                        outputThread = null;
                        return;
                    }
                }
                if (listener != null) {
                    listener.accept(size);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Size readSize(MediaFormat format) {
        if (format.containsKey(MediaFormat.KEY_CROP_RIGHT) && format.containsKey(MediaFormat.KEY_CROP_BOTTOM)
                && format.containsKey(MediaFormat.KEY_CROP_LEFT) && format.containsKey(MediaFormat.KEY_CROP_TOP)) {
            int width = format.getInteger(MediaFormat.KEY_CROP_RIGHT)
                    - format.getInteger(MediaFormat.KEY_CROP_LEFT) + 1;
            int height = format.getInteger(MediaFormat.KEY_CROP_BOTTOM)
                    - format.getInteger(MediaFormat.KEY_CROP_TOP) + 1;
            return new Size(width, height);
        }
        return new Size(format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT));
    }
}
