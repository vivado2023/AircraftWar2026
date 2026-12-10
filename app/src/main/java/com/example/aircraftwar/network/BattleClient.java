package com.example.aircraftwar.network;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class BattleClient {
    private final Socket socket = new Socket();
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private volatile PrintWriter output;
    private volatile boolean closed;

    public void connect(
            String host, int difficulty,
            Consumer<JSONObject> onMessage, Runnable onDisconnected
    ) {
        new Thread(() -> {
            try {
                socket.connect(new InetSocketAddress(host, 8888), 5000);
                output = new PrintWriter(new OutputStreamWriter(
                        socket.getOutputStream(), StandardCharsets.UTF_8), true);

                // 连上后先声明所选难度，服务器按难度配对（同难度才开局）
                output.println("{\"type\":\"JOIN\",\"difficulty\":" + difficulty + "}");

                try (var reader = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while (!closed && (line = reader.readLine()) != null) {
                        onMessage.accept(new JSONObject(line));
                    }
                }
            } catch (Exception e) {
                if (!closed) {
                    android.util.Log.w("Lab5Battle", "Battle connection failed", e);
                }
            } finally {
                boolean notify = !closed;
                close();
                if (notify) {
                    onDisconnected.run();
                }
            }
        }, "battle-receiver").start();
    }

    public synchronized void sendScore(int score, boolean dead) {
        if (closed || output == null) {
            return;
        }

        sender.execute(() -> {
            String type = dead ? "DEAD" : "SCORE";
            output.println("{\"type\":\"" + type + "\",\"score\":" + score + "}");
            if (output.checkError()) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
        });
    }

    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        sender.shutdownNow();
    }
}