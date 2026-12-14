package com.anonymous.scrcpyx.core.decoder;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;


import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class VideoDecoder {
    private volatile MediaCodec mCodec;
    private volatile Worker mWorker;
    private AtomicBoolean mIsConfigured = new AtomicBoolean(false);

    public void decodeSample(byte[] data, int offset, int size, long presentationTimeUs, int flags) {
        Worker worker = mWorker;
        if (worker != null) {
            try {
                worker.decodeSample(data, offset, size, presentationTimeUs, flags);
            } catch (Exception e) {
                Log.e("Scrcpy", e.toString());
            }
        }
    }

    public void configure(Surface surface, int width, int height, ByteBuffer csd0, ByteBuffer csd1) {
        configure(surface, width, height, csd0, csd1, null);
    }

    public void configure(Surface surface, int width, int height, ByteBuffer csd0, ByteBuffer csd1,
                          Runnable firstFrameRendered) {
        Worker worker = mWorker;
        if (worker != null) {
            try {
                worker.configure(surface, width, height, csd0, csd1, firstFrameRendered);
            } catch (Exception e) {
                Log.e("Scrcpy", e.toString());
            }
        }
    }

    public void getVideoSize(int[] size) {
        if (mWorker != null) {
            mWorker.getVideoSize(size);
        }
    }


    public synchronized void start(AtomicInteger signal) {
        if (mWorker == null) {
            mWorker = new Worker(signal);
            mWorker.setRunning(true);
            mWorker.start();
        }
    }

    public synchronized void stop() {
        if (mWorker != null) {
            mWorker.setRunning(false);
            mWorker = null;
            mIsConfigured.set(false);
            releaseCodec();
        }
    }

    private void releaseCodec() {
        MediaCodec codec = mCodec;
        mCodec = null;
        if (codec != null) {
            codec.release();
        }
    }

    private class Worker extends Thread {

        private AtomicBoolean mIsRunning = new AtomicBoolean(false);
        private AtomicInteger outputChangedSignal;

        Worker(AtomicInteger outputChangedSignal) {
            this.outputChangedSignal = outputChangedSignal;
        }

        private void setRunning(boolean isRunning) {
            mIsRunning.set(isRunning);
        }

        private void configure(Surface surface, int width, int height, ByteBuffer csd0,
                               ByteBuffer csd1, Runnable firstFrameRendered) {
            synchronized (VideoDecoder.this) {
                if (!mIsRunning.get()) {
                    return;
                }
                mIsConfigured.set(false);
                releaseCodec();
                MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
                format.setByteBuffer("csd-0", csd0);
                format.setByteBuffer("csd-1", csd1);
                try {
                    mCodec = MediaCodec.createDecoderByType("video/avc");
                } catch (IOException e) {
                    throw new RuntimeException("Failed to create codec", e);
                }
                mCodec.configure(format, surface, null, 0);
                if (firstFrameRendered != null) {
                    AtomicBoolean reported = new AtomicBoolean();
                    mCodec.setOnFrameRenderedListener((codec, pts, renderTime) -> {
                        if (mIsRunning.get() && codec == mCodec && reported.compareAndSet(false, true)) {
                            firstFrameRendered.run();
                        }
                    }, new Handler(Looper.getMainLooper()));
                }
                mCodec.start();
                mIsConfigured.set(true);
            }
        }

        public void getVideoSize(int[] s) {
            if (mIsConfigured.get() && mIsRunning.get()) {
                MediaFormat outputFormat = mCodec.getOutputFormat();
                s[0] = outputFormat.getInteger(MediaFormat.KEY_WIDTH);
                s[1] = outputFormat.getInteger(MediaFormat.KEY_HEIGHT);
            }
        }


        @SuppressWarnings("deprecation")
        public void decodeSample(byte[] data, int offset, int size, long presentationTimeUs, int flags) {
            MediaCodec codec = mCodec;
            if (codec != null && mIsConfigured.get() && mIsRunning.get()) {
                int index = codec.dequeueInputBuffer(-1);
                if (index >= 0) {
                    ByteBuffer buffer;

                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                        buffer = codec.getInputBuffers()[index];
                        buffer.clear();
                    } else {
                        buffer = codec.getInputBuffer(index);
                    }
                    if (buffer != null) {
                        buffer.put(data, offset, size);
                        codec.queueInputBuffer(index, 0, size, presentationTimeUs, flags);
                    }
                }
            }
        }

        @Override
        public void run() {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (mIsRunning.get()) {
                MediaCodec codec = mCodec;
                if (codec != null && mIsConfigured.get()) {
                    try {
                        int index = codec.dequeueOutputBuffer(info, 5000);
                        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            outputChangedSignal.incrementAndGet();
                        }
                        if (index >= 0) {
                            // setting true is telling system to render frame onto Surface
                            codec.releaseOutputBuffer(index, true);
                            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) == MediaCodec.BUFFER_FLAG_END_OF_STREAM) {
                                break;
                            }
                        }
                    } catch (IllegalStateException ignored) {
                        // The stream can replace the codec while this worker is draining it.
                    }
                } else {
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
    }
}
