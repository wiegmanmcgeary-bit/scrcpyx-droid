package com.anonymous.scrcpyx;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.util.Log;
import android.util.Size;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import com.anonymous.scrcpyx.core.codec.ControlCodec;
import com.anonymous.scrcpyx.core.decoder.AudioDecoder;
import com.anonymous.scrcpyx.core.decoder.VideoDecoder;
import com.anonymous.scrcpyx.core.model.AudioPacket;
import com.anonymous.scrcpyx.core.model.VideoPacket;
import com.anonymous.scrcpyx.mgr.MgrClient;
import com.anonymous.scrcpyx.mgr.ProxyClient;
import com.anonymous.scrcpyx.stats.MovingFpsCounter;
import com.anonymous.scrcpyx.stats.SimpleDelayEstimator;
import com.genymobile.scrcpy.Options;
import com.genymobile.scrcpy.control.ControlMessage;
import com.genymobile.scrcpy.device.Position;
import scrcpyx.mgr.v1.StartScrcpyServerRequest;
import scrcpyx.mgr.v1.StartScrcpyServerResponse;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;


public class Scrcpy extends Service {

    public static final Scrcpy scrcpy = new Scrcpy();
    private static ConcurrentMap<String, Scrcpy> sessions = new ConcurrentHashMap<>();

    private static final int WORKER_CNT = 4;

    private boolean videoNeedsConfiguration = true;


    private final AtomicReference<ExecutorService> workersRef = new AtomicReference<>(null);
    private final AtomicReference<ExecutorService> connectedWorkers = new AtomicReference<>();
    private final VideoDecoder videoDecoder = new VideoDecoder();
    private final AtomicInteger decoderSignal = new AtomicInteger(0);
    private Surface surface;
    private volatile Size videoSize;
    private final AudioDecoder audioDecoder = new AudioDecoder();
    private final BlockingQueue<byte[]> event = new LinkedBlockingQueue<>();


    // ok to race
    public SimpleDelayEstimator delayEstimator = new SimpleDelayEstimator();
    public MovingFpsCounter fpsCounter = new MovingFpsCounter();

    public ScrcpyStats getStatus() {
        ScrcpyStats stats = new ScrcpyStats();
        Size size = videoSize;
        if (size != null) {
            stats.setW(size.getWidth());
            stats.setH(size.getHeight());
        }
        stats.setDelay(delayEstimator.getNetworkDelayMs());
        stats.setFps((int) fpsCounter.getFps());
        return stats;
    }

    public static Scrcpy open(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) {
            return scrcpy;
        }
        Scrcpy scrcpy = new Scrcpy();
        // compute require api level 24
        Scrcpy ret = sessions.putIfAbsent(sessionId, scrcpy);
        if (ret != null) {
            return ret;
        }
        return scrcpy;
    }

    public static void close(String sessionId) {
        Scrcpy scrcpy = sessions.remove(sessionId);
        if (scrcpy != null) {
            // caller call stop?
            scrcpy.stop();
        }
    }


    public synchronized void start(String serverAdr, String did, String app, List<String> args, ServiceCallbacks callbacks) {
        String[] serverInfo = serverAdr.split(":");
        String serverHost = serverInfo[0];
        int serverPort = serverInfo.length == 2 ? Integer.parseInt(serverInfo[1]) : 443;
        Options options = Options.parse(args.toArray(new String[0]));
        stop();
        ExecutorService workers = Executors.newFixedThreadPool(WORKER_CNT);
        workersRef.set(workers);

        Log.e("ScrcpyxView", String.format("Starting Scrcpyx Server at %s %s %s %s", serverAdr, did, app, args));
        workers.submit(() -> {
            // video, audio, control
            SimpleChannel[] chs = {null, null, null};
            // scrcpy client args + scrcpy server args, currently only server args
            try {
                MgrClient.setServer(serverAdr);
                StartScrcpyServerResponse rsp = MgrClient.getClient().startScrcpyServer(StartScrcpyServerRequest.newBuilder()
                        .setDid(did)
                        .addAllArgs(args)
                        .build());
                // wait server startup
                Thread.sleep(1000);
                String[] s = {
                        options.getVideo() ? "video" : null,
                        options.getAudio() ? "audio" : null,
                        options.getControl() ? "control" : null
                };
                SimpleChannel firstCh = null;
                for (int i = 0; i < s.length; i++) {
                    if (s[i] == null) {
                        continue;
                    }
                    SimpleChannel ch = new SimpleChannel();
                    ch.chName = s[i];
                    ch.chType = i;
                    ch.socket = ProxyClient.connect(serverHost, serverPort, rsp.getSessionId());
                    ch.in = new DataInputStream(ch.socket.getInputStream());
                    ch.out = new DataOutputStream(ch.socket.getOutputStream());
                    chs[i] = ch;
                    if (firstCh == null) {
                        firstCh = ch;
                    }
                }
//                firstCh.waitReady();

                if (firstCh != null) {
                    byte[] meta = new byte[64];
                    firstCh.in.readFully(meta, 0, 64);
                    String ascii = new String(meta, StandardCharsets.UTF_8);
                    Log.d("Scrcpy", "connected to : " + ascii);
                }

                synchronized (this) {
                    if (workersRef.get() != workers) {
                        return;
                    }
                    connectedWorkers.set(workers);
                    videoDecoder.start(decoderSignal);
                    audioDecoder.start();
                    delayEstimator = new SimpleDelayEstimator();
                    fpsCounter = new MovingFpsCounter();
                }

                SimpleChannel control = chs[2];
                if (control != null) {
                    Thread.sleep(500);
                    // -S, --turn-screen-off
                    sendEvent(ControlMessage.createSetDisplayPower(false));
                    // --start-app
                    if (app != null && !app.isBlank()) {
                        sendEvent(ControlMessage.createStartApp(app));
                    }
                }

                ExecutorCompletionService<Void> channels = new ExecutorCompletionService<>(workers);
                int channelCount = 0;
                for (SimpleChannel channel : chs) {
                    if (channel != null) {
                        channels.submit(() -> {
                            loop(channel.in, channel.out, channel.chType, workers, options, callbacks);
                            return null;
                        });
                        channelCount++;
                    }
                }
                if (channelCount > 0) {
                    channels.take().get();
                }
            } catch (Exception e) {
                if (workersRef.get() == workers && callbacks != null) {
                    Log.e("Scrcpy", "Mirroring session failed", e);
                }
            } finally {
                for (SimpleChannel ch : chs) {
                    if (ch == null || ch.socket == null) {
                        continue;
                    }
                    try {
                        ch.socket.close();
                    } catch (IOException ignored) {
                    }
                }
                workers.shutdownNow();
                connectedWorkers.compareAndSet(workers, null);
                if (workersRef.compareAndSet(workers, null) && callbacks != null) {
                    callbacks.errorDisconnect();
                }
            }
        });
    }

    public synchronized void stop() {
        ExecutorService workers = workersRef.getAndSet(null);
        connectedWorkers.set(null);
        if (workers != null) {
            workers.shutdownNow();
        }
        videoSize = null;
        event.clear();
        videoNeedsConfiguration = true;
        videoDecoder.stop();
        audioDecoder.stop();
    }

    public boolean isConnected() {
        ExecutorService activeWorkers = workersRef.get();
        return activeWorkers != null && activeWorkers == connectedWorkers.get();
    }

    public synchronized void attachSurface(Surface newSurface) {
        surface = newSurface;
        videoDecoder.start(decoderSignal);
        videoNeedsConfiguration = true;
    }

    public synchronized void detachSurface() {
        surface = null;
        videoDecoder.stop();
        videoNeedsConfiguration = true;
    }

    private synchronized boolean configureVideo(ExecutorService workers, VideoPacket.StreamSettings settings,
                                                Size initialSize, ServiceCallbacks callbacks) {
        if (workersRef.get() != workers || surface == null || !surface.isValid()) {
            return false;
        }
        if (videoNeedsConfiguration) {
            Size size = videoSize != null ? videoSize : initialSize;
            videoDecoder.configure(surface, size.getWidth(), size.getHeight(), settings.sps, settings.pps,
                    outputSize -> reportVideoSize(workers, outputSize, callbacks));
            videoNeedsConfiguration = false;
        }
        return true;
    }

    private void reportVideoSize(ExecutorService workers, Size size, ServiceCallbacks callbacks) {
        Size previous;
        synchronized (this) {
            if (workersRef.get() != workers || size.getWidth() <= 0 || size.getHeight() <= 0) {
                return;
            }
            previous = videoSize;
            videoSize = size;
        }
        boolean landscape = size.getWidth() > size.getHeight();
        if (callbacks != null && (previous == null || landscape != (previous.getWidth() > previous.getHeight()))) {
            callbacks.loadNewRotation();
        }
    }

    public void sendTouchEvent(MotionEvent touch_event, int idx, int w, int h) {
        Log.e("ScrcpyxView", String.format("sendTouchEvent (%s,%s) [%sx%s]", touch_event.getX(), touch_event.getY(), w, h));
        if (touch_event.getPointerCount() != 1) {
            return;
        }
        Size size = videoSize;
        if (!isConnected() || size == null || w <= 0 || h <= 0) {
            return;
        }
        int ww = size.getWidth();
        int hh = size.getHeight();
        float xMod = ((float) ww) / w;
        float yMod = ((float) hh) / h;
        ControlMessage msg = ControlMessage.createInjectTouchEvent(
                touch_event.getActionMasked(), idx,
                new Position((int) (touch_event.getX(idx) * xMod), (int) (touch_event.getY(idx) * yMod), ww, hh),
                touch_event.getPressure(),
                touch_event.getActionButton(),
                touch_event.getButtonState()
        );
        event.offer(ControlCodec.encode(msg));
    }

    public void sendEvent(ControlMessage msg) {
        event.offer(ControlCodec.encode(msg));
    }

    public void sendKeyEvent(int keycode) {
        if (isConnected()) {
            event.offer(ControlCodec.encode(ControlMessage.createInjectKeycode(
                    KeyEvent.ACTION_DOWN, keycode, 0, 0
            )));
            try {
                // remote this
                Thread.sleep(100);
            } catch (InterruptedException e) {
            }
            event.offer(ControlCodec.encode(ControlMessage.createInjectKeycode(
                    KeyEvent.ACTION_UP, keycode, 0, 0
            )));
        }
    }

    public void sendKeyEvent(KeyEvent evt) {
        event.offer(ControlCodec.encode(ControlMessage.createInjectKeycode(
                evt.getAction(), evt.getKeyCode(),
                evt.getRepeatCount(), evt.getMetaState()
        )));
    }

    private void loop(DataInputStream dataInputStream, DataOutputStream dataOutputStream, int chType,
                      ExecutorService workers, Options options, ServiceCallbacks callbacks)
            throws InterruptedException, IOException {
        Size initialSize = null;
        if (chType == 0) {
            byte[] buf = new byte[4];
            dataInputStream.readFully(buf);
            String codec = new String(buf, StandardCharsets.US_ASCII);
            initialSize = new Size(dataInputStream.readInt(), dataInputStream.readInt());
            Log.d("Scrcpy", "Video header: " + codec + " " + initialSize);
            reportVideoSize(workers, initialSize, callbacks);
        } else if (chType == 1) {
            byte[] buf = new byte[4];
            dataInputStream.readFully(buf);
            String codec = new String(buf, StandardCharsets.US_ASCII);
            Log.e("Scrcpy", "audio codec :" + codec);
        }

        VideoPacket.StreamSettings streamSettings = null;
        while (workersRef.get() == workers && !Thread.currentThread().isInterrupted()) {
            if (chType == 2) {
                byte[] sendevent = event.poll(3, TimeUnit.SECONDS);
                if (sendevent != null) {
                    dataOutputStream.write(sendevent);
                }
                continue;
            }

            long pts = dataInputStream.readLong();
            int size = dataInputStream.readInt();
            if (size > 4 * 1024 * 1024) {  // 如果单个数据包大于 4m ，直接断开连接
                return;
            }
            byte[] packet = new byte[size];
            dataInputStream.readFully(packet);
            if (chType == 0) {
                VideoPacket videoPacket = VideoPacket.parsePts(pts);
                delayEstimator.onFrameArrived(videoPacket.presentationTimeStamp);
                fpsCounter.onFrame(videoPacket.presentationTimeStamp);
                videoPacket.presentationTimeStamp = 0;
                if (videoPacket.flag == VideoPacket.Flag.CONFIG) {
                    VideoPacket.StreamSettings newSettings = VideoPacket.getStreamSettings(packet);
                    if (streamSettings == null || !streamSettings.sps.equals(newSettings.sps)
                            || !streamSettings.pps.equals(newSettings.pps)) {
                        streamSettings = newSettings;
                        synchronized (this) {
                            if (workersRef.get() == workers) {
                                videoNeedsConfiguration = true;
                            }
                        }
                    }
                } else if (videoPacket.flag != VideoPacket.Flag.END && streamSettings != null
                        && configureVideo(workers, streamSettings, initialSize, callbacks)) {
                    videoDecoder.decodeSample(packet, 0, packet.length, videoPacket.presentationTimeStamp,
                            videoPacket.flag.getFlag());
                }
            } else if (chType == 1) {
                AudioPacket audioPacket = AudioPacket.parsePts(pts);
                audioPacket.presentationTimeStamp = 0;
                if (audioPacket.flag == AudioPacket.Flag.CONFIG) {
                    audioDecoder.configure(packet, options);
                } else if (audioPacket.flag == AudioPacket.Flag.END) {
                    // need close stream
                    Log.e("Scrcpy", "Audio END ... ");
                } else {
                    audioDecoder.decodeSample(packet, 0, packet.length,
                            audioPacket.presentationTimeStamp, audioPacket.flag.getFlag()
                    );
                }
            }
        }
    }

    public interface ServiceCallbacks {
        void loadNewRotation();

        void errorDisconnect();
    }

    private static class SimpleChannel extends Binder {
        private Socket socket;
        private int chType;
        private String chName;
        private DataInputStream in;
        private DataOutputStream out;

        public void waitReady() throws IOException {
            int attempts = 5;
            int waitResolutionCount = 10;
            while (in.available() <= 0 && waitResolutionCount > 0) {
                waitResolutionCount--;
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ignore) {
                }
            }
            if (in.available() <= 0) {
                throw new IOException("can't read socket Resolution : " + attempts);
            }
        }
    }

    public class MyServiceBinder extends Binder {
        public Scrcpy getService() {
            return Scrcpy.this;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return mBinder;
    }

    private final IBinder mBinder = new MyServiceBinder();

}
