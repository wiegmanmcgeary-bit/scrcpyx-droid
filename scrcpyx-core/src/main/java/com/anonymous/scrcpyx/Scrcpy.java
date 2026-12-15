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
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusException;
import scrcpyx.mgr.v1.ScrcpyxMgrServiceGrpc;
import scrcpyx.mgr.v1.StartScrcpyServerRequest;
import scrcpyx.mgr.v1.StartScrcpyServerResponse;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;


public class Scrcpy extends Service {

    public static final Scrcpy scrcpy = new Scrcpy();
    private static ConcurrentMap<String, Scrcpy> sessions = new ConcurrentHashMap<>();

    private static final int WORKER_CNT = 4;

    private volatile Options options;
    private final AtomicReference<ExecutorService> workersRef = new AtomicReference<>(null);
    private final AtomicReference<ExecutorService> connectedWorkers = new AtomicReference<>(null);
    private final VideoDecoder videoDecoder = new VideoDecoder();
    private final AtomicInteger decoderSignal = new AtomicInteger(0);
    private Surface surface;
    private boolean videoNeedsConfiguration = true;
    private volatile Size videoSize;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    // currently used for signal video size change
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
        URI address = URI.create("tcp://" + serverAdr);
        String serverHost = address.getHost();
        int serverPort = address.getPort() < 0 ? 443 : address.getPort();
        Options sessionOptions = Options.parse(args.toArray(new String[0]));
        options = sessionOptions;
        videoSize = null;
        videoNeedsConfiguration = true;
        event.clear();

        ExecutorService workers = Executors.newFixedThreadPool(WORKER_CNT);
        ExecutorService oldWorkers = workersRef.getAndSet(workers);
        if (oldWorkers != null) {
            oldWorkers.shutdownNow();
            closeSockets();
        }

        Log.e("ScrcpyxView", String.format("Starting Scrcpyx Server at %s %s %s %s", serverAdr, did, app, args));
        workers.submit(() -> {
            // video, audio, control
            SimpleChannel[] chs = {null, null, null};
            // scrcpy client args + scrcpy server args, currently only server args
            boolean startingDevice = false;
            boolean managerUnavailable = false;
            try {
                ManagedChannel manager = MgrClient.connect(serverAdr);
                StartScrcpyServerResponse rsp;
                try {
                    rsp = ScrcpyxMgrServiceGrpc.newBlockingV2Stub(manager)
                            .withDeadlineAfter(6, TimeUnit.SECONDS)
                            .startScrcpyServer(StartScrcpyServerRequest.newBuilder()
                                    .setDid(did).addAllArgs(args).build());
                } finally {
                    manager.shutdownNow();
                }
                startingDevice = true;
                if (callbacks != null) {
                    callbacks.onStartingMirror();
                }
                // wait server startup
                Thread.sleep(1000);
                String[] s = {
                        sessionOptions.getVideo() ? "video" : null,
                        sessionOptions.getAudio() ? "audio" : null,
                        sessionOptions.getControl() ? "control" : null
                };
                SimpleChannel firstCh = null;
                for (int i = 0; i < s.length; i++) {
                    if (s[i] == null) {
                        continue;
                    }
                    SimpleChannel ch = new SimpleChannel();
                    ch.chName = s[i];
                    ch.chType = i;
                    chs[i] = ch;
                    ch.socket = ProxyClient.connect(serverHost, serverPort, rsp.getSessionId());
                    sockets.add(ch.socket);
                    if (workersRef.get() != workers) {
                        return;
                    }
                    ch.in = new DataInputStream(ch.socket.getInputStream());
                    ch.out = new DataOutputStream(ch.socket.getOutputStream());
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

                if (!markConnected(workers)) {
                    return;
                }
                if (callbacks != null) {
                    callbacks.onWaitingForVideo();
                }

                List<Callable<String>> tasks = createTasks(chs, workers, sessionOptions, callbacks);
                delayEstimator = new SimpleDelayEstimator();
                fpsCounter = new MovingFpsCounter();

                SimpleChannel control = chs[2];
                if (control != null && app != null && !app.trim().isEmpty()) {
                    Thread.sleep(500);
                    if (connectedWorkers.get() == workers) {
                        sendEvent(ControlMessage.createStartApp(app));
                    }
                }

                workers.invokeAny(tasks);
            } catch (Exception e) {
                Log.e("Scrcpy", "error" + e.getMessage());
                if (!startingDevice && e instanceof StatusException) {
                    Status.Code code = ((StatusException) e).getStatus().getCode();
                    managerUnavailable = code == Status.Code.UNAVAILABLE || code == Status.Code.DEADLINE_EXCEEDED;
                }
            } finally {
                for (SimpleChannel ch : chs) {
                    if (ch == null || ch.socket == null) {
                        continue;
                    }
                    try {
                        ch.socket.close();
                    } catch (IOException ignored) {
                    } finally {
                        sockets.remove(ch.socket);
                    }
                }
                workers.shutdownNow();
                connectedWorkers.compareAndSet(workers, null);
                if (workersRef.compareAndSet(workers, null)) {
                    if (callbacks != null) {
                        callbacks.onConnectionEnded(managerUnavailable);
                    }
                }
            }
        });
    }

    private synchronized boolean markConnected(ExecutorService workers) {
        if (workersRef.get() != workers) {
            return false;
        }
        videoDecoder.start(decoderSignal);
        audioDecoder.start();
        connectedWorkers.set(workers);
        return true;
    }

    public synchronized void stop() {
        ExecutorService es = workersRef.getAndSet(null);
        if (es != null) {
            es.shutdownNow();
        }
        connectedWorkers.set(null);
        videoSize = null;
        videoNeedsConfiguration = true;
        event.clear();
        closeSockets();
        videoDecoder.stop();
        try {
            audioDecoder.stop();
        } catch (IllegalStateException error) {
            Log.w("Scrcpy", "Audio decoder closed during shutdown", error);
        }
    }

    private void closeSockets() {
        for (Socket socket : sockets) {
            try {
                socket.close();
            } catch (IOException ignored) {
            } finally {
                sockets.remove(socket);
            }
        }
    }

    private boolean canControl() {
        return isConnected() && options != null && options.getControl();
    }

    private List<Callable<String>> createTasks(SimpleChannel[] chs, ExecutorService workers,
                                              Options sessionOptions, ServiceCallbacks callbacks) {
        List<Callable<String>> tasks = new ArrayList<>();
        for (SimpleChannel ch : chs) {
            if (ch == null || ch.socket == null) {
                continue;
            }
            tasks.add(() -> {
                try {
                    Log.d("Scrcpy", ch.chName + " started");
                    loop(ch.in, ch.out, ch.chType, workers, sessionOptions, callbacks);
                } catch (IOException | RuntimeException error) {
                    if (ch.chType != 0) {
                        throw error;
                    }
                    // A broken video stream ends the session even if audio or control is still open.
                    Log.d("Scrcpy", "Video stream closed", error);
                } finally {
                    Log.d("Scrcpy", ch.chName + " stopped");
                }
                return "";
            });
        }
        return tasks;
    }

    public boolean isConnected() {
        ExecutorService workers = workersRef.get();
        return workers != null && workers == connectedWorkers.get();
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
                    output -> reportVideoSize(workers, output, callbacks),
                    callbacks == null ? null : callbacks::onFirstFrameRendered);
            videoDecoder.start(decoderSignal);
            videoNeedsConfiguration = false;
        }
        return true;
    }

    private void reportVideoSize(ExecutorService workers, Size size, ServiceCallbacks callbacks) {
        Size previous;
        synchronized (this) {
            if (workersRef.get() != workers || size.getWidth() <= 0 || size.getHeight() <= 0 || size.equals(videoSize)) {
                return;
            }
            previous = videoSize;
            videoSize = size;
        }
        if (callbacks != null) {
            callbacks.onStreamSizeChanged(size.getWidth(), size.getHeight());
            boolean landscape = size.getWidth() > size.getHeight();
            boolean wasLandscape = previous != null && previous.getWidth() > previous.getHeight();
            if (!callbacks.usesAdaptiveViewport() && landscape != wasLandscape) {
                callbacks.loadNewRotation();
            }
        }
    }

    public void sendTouchEvent(MotionEvent touch_event, int idx, int w, int h) {
        Size size = videoSize;
        if (!canControl() || size == null || w <= 0 || h <= 0 || touch_event.getPointerCount() != 1) {
            return;
        }
        int ww = size.getWidth();
        int hh = size.getHeight();
        float xMod = ((float) ww) / w;
        float yMod = ((float) hh) / h;
        ControlMessage msg = ControlMessage.createInjectTouchEvent(
                touch_event.getActionMasked(), idx,
                new Position(Math.max(0, Math.min(ww - 1, (int) (touch_event.getX(idx) * xMod))),
                        Math.max(0, Math.min(hh - 1, (int) (touch_event.getY(idx) * yMod))), ww, hh),
                touch_event.getPressure(),
                touch_event.getActionButton(),
                touch_event.getButtonState()
        );
        event.offer(ControlCodec.encode(msg));
    }

    public void sendEvent(ControlMessage msg) {
        if (canControl()) {
            event.offer(ControlCodec.encode(msg));
        }
    }

    public void sendKeyEvent(int keycode) {
        if (canControl()) {
            event.offer(ControlCodec.encode(ControlMessage.createInjectKeycode(
                    KeyEvent.ACTION_DOWN, keycode, 0, 0
            )));
            event.offer(ControlCodec.encode(ControlMessage.createInjectKeycode(
                    KeyEvent.ACTION_UP, keycode, 0, 0
            )));
        }
    }

    public void sendKeyEvent(KeyEvent evt) {
        if (!canControl()) {
            return;
        }
        event.offer(ControlCodec.encode(ControlMessage.createInjectKeycode(
                evt.getAction(), evt.getKeyCode(),
                evt.getRepeatCount(), evt.getMetaState()
        )));
    }

    private void loop(DataInputStream input, DataOutputStream output, int type,
                      ExecutorService workers, Options sessionOptions, ServiceCallbacks callbacks)
            throws InterruptedException, IOException {
        Size initialSize = null;
        if (type == 0 || type == 1) {
            byte[] codec = new byte[4];
            input.readFully(codec);
            if (type == 0) {
                initialSize = new Size(input.readInt(), input.readInt());
                if (initialSize.getWidth() <= 0 || initialSize.getHeight() <= 0) {
                    throw new IOException("Invalid video dimensions");
                }
                reportVideoSize(workers, initialSize, callbacks);
            }
            Log.d("Scrcpy", "Stream codec: " + new String(codec, StandardCharsets.US_ASCII));
        }

        VideoPacket.StreamSettings streamSettings = null;
        while (workersRef.get() == workers && !Thread.currentThread().isInterrupted()) {
            if (type == 2) {
                byte[] command = event.poll(3, TimeUnit.SECONDS);
                if (command != null) {
                    output.write(command);
                }
                continue;
            }

            long pts = input.readLong();
            int length = input.readInt();
            if (length < 0 || length > 4 * 1024 * 1024) {
                throw new IOException("Invalid stream packet length");
            }
            byte[] packet = new byte[length];
            input.readFully(packet);
            if (type == 0) {
                VideoPacket video = VideoPacket.parsePts(pts);
                if (video.flag == VideoPacket.Flag.CONFIG) {
                    VideoPacket.StreamSettings settings = VideoPacket.getStreamSettings(packet);
                    if (streamSettings == null || !streamSettings.sps.equals(settings.sps)
                            || !streamSettings.pps.equals(settings.pps)) {
                        streamSettings = settings;
                        synchronized (this) {
                            if (workersRef.get() == workers) {
                                videoNeedsConfiguration = true;
                            }
                        }
                    }
                } else if (video.flag != VideoPacket.Flag.END && streamSettings != null
                        && configureVideo(workers, streamSettings, initialSize, callbacks)) {
                    delayEstimator.onFrameArrived(video.presentationTimeStamp);
                    fpsCounter.onFrame(video.presentationTimeStamp);
                    videoDecoder.decodeSample(packet, 0, length, video.presentationTimeStamp, video.flag.getFlag());
                }
            } else {
                AudioPacket audio = AudioPacket.parsePts(pts);
                if (audio.flag == AudioPacket.Flag.CONFIG) {
                    audioDecoder.configure(packet, sessionOptions);
                } else if (audio.flag != AudioPacket.Flag.END) {
                    audioDecoder.decodeSample(packet, 0, length, 0, audio.flag.getFlag());
                }
            }
        }
    }

    public interface ServiceCallbacks {
        void loadNewRotation();

        void errorDisconnect();

        default void onStartingMirror() {}

        default void onWaitingForVideo() {}

        default void onStreamSizeChanged(int width, int height) {}

        default void onFirstFrameRendered() {}

        default void onConnectionEnded(boolean managerUnavailable) {
            errorDisconnect();
        }

        default boolean usesAdaptiveViewport() {
            return false;
        }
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
