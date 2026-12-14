package com.anonymous.scrcpyx.mgr;

/**
 * @author VV
 * @date 12/7/2025
 */

import javax.net.ssl.*;
import java.net.InetSocketAddress;
import java.util.Collections;

public class ProxyClient {
    public static SSLSocket connect(String address, int port, String sniHost) throws Exception {
        // Create socket
        SSLSocket socket = (SSLSocket) MgrClient.getSslFactory().createSocket();
        try {
            socket.connect(new InetSocketAddress(address, port), 5000);
            socket.setSoTimeout(5000);
            SSLParameters params = socket.getSSLParameters();
            params.setServerNames(Collections.singletonList(new SNIHostName(sniHost)));
            socket.setSSLParameters(params);
            socket.startHandshake();
            socket.setSoTimeout(0);
            return socket;
        } catch (Exception failure) {
            try {
                socket.close();
            } catch (Exception closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    public static SSLSocket connect2(String address, int port, String sniHost) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, null, null);

        SSLSocketFactory factory = context.getSocketFactory();
        SSLSocket socket = (SSLSocket) factory.createSocket();

        // Connect TCP
        socket.connect(new InetSocketAddress(address, port), 5000);

        // Configure SNI
        SSLParameters params = socket.getSSLParameters();
        params.setServerNames(Collections.singletonList(new SNIHostName(sniHost)));
        socket.setSSLParameters(params);

        // Start TLS handshake
        socket.startHandshake();

        return socket;
    }
}

