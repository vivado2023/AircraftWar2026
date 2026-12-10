package com.example.aircraftwar.network;

import android.app.Activity;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

public final class CloudRanks {
    private CloudRanks() {}

    public static void show(Activity activity, String host, int difficulty) {
        request(activity, host, difficulty, null, body -> {
            try {
                JSONArray rows = new JSONArray(body);
                StringBuilder list = new StringBuilder();

                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    list.append(i + 1).append(". ")
                            .append(row.getString("name")).append("   ")
                            .append(row.getInt("score")).append(" 分\n");
                }

                new AlertDialog.Builder(activity)
                        .setTitle("云排行榜 · " + difficultyName(difficulty))
                        .setMessage(list.length() == 0 ? "暂无成绩" : list.toString())
                        .setPositiveButton("关闭", null)
                        .show();
            } catch (Exception e) {
                Toast.makeText(activity, "榜单数据格式错误", Toast.LENGTH_SHORT).show();
            }
        }, error -> Toast.makeText(
                activity, "查询失败：" + error, Toast.LENGTH_LONG).show());
    }

    private static String difficultyName(int difficulty) {
        switch (difficulty) {
            case 1:
                return "普通模式";
            case 2:
                return "困难模式";
            case 0:
            default:
                return "简单模式";
        }
    }

    public static void request(
            Activity activity, String host, int difficulty, JSONObject body,
            Consumer<String> onSuccess, Consumer<String> onError
    ) {
        new Thread(() -> {
            try {
                String response = exchange(host, difficulty, body);
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        onSuccess.accept(response);
                    }
                });
            } catch (Exception e) {
                android.util.Log.w("Lab5Ranking", "Ranking request failed", e);
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        onError.accept(e.getMessage());
                    }
                });
            }
        }, "cloud-ranks").start();
    }

    private static String exchange(String host, int difficulty, JSONObject body)
            throws IOException {
        HttpURLConnection connection = (HttpURLConnection)
                new URL("http://" + host + ":8080/api/ranks?difficulty=" + difficulty)
                        .openConnection();

        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);

            if (body != null) {
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (var stream = connection.getOutputStream()) {
                    stream.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }

            int status = connection.getResponseCode();
            if (status != 200) {
                throw new IOException("HTTP " + status);
            }

            try (var reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder result = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    result.append(line);
                }
                return result.toString();
            }
        } finally {
            connection.disconnect();
        }
    }
}