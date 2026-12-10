package aircraftwar.server;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

public final class Lab5Server {
    private static final Gson GSON = new Gson();
    private static final String DB = "jdbc:sqlite:data/ranks.db";

    /** 按难度（0 简单 / 1 普通 / 2 困难）分开的等待队列：同难度才配对 */
    private static final Map<Integer, Player> WAITING = new HashMap<>();

    public static void main(String[] args) throws Exception {
        Files.createDirectories(Path.of("data"));
        try (var db = DriverManager.getConnection(DB);
             var statement = db.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS ranks (
                        id TEXT PRIMARY KEY,
                        name TEXT NOT NULL,
                        score INTEGER NOT NULL
                    )
                    """);
            // 旧库迁移：v1 表没有 difficulty 列，补一列（默认 0=简单）
            boolean hasDifficulty = false;
            try (var columns = statement.executeQuery("PRAGMA table_info(ranks)")) {
                while (columns.next()) {
                    if ("difficulty".equals(columns.getString("name"))) {
                        hasDifficulty = true;
                    }
                }
            }
            if (!hasDifficulty) {
                statement.executeUpdate(
                        "ALTER TABLE ranks ADD COLUMN difficulty INTEGER DEFAULT 0");
            }
        }

        // HTTP 端口可用环境变量覆盖（默认 8080；本机 8080 被占用时可临时改端口）
        int httpPort = Integer.parseInt(
                System.getenv().getOrDefault("AIRCRAFTWAR_HTTP_PORT", "8080"));

        HttpServer http = HttpServer.create(new InetSocketAddress(httpPort), 0);
        http.createContext("/api/ranks", Lab5Server::handleRanks);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        try (ServerSocket tcp = new ServerSocket(8888)) {
            http.start();
            System.out.println("Battle TCP :8888 | Ranking HTTP :" + httpPort);

            while (true) {
                Socket socket = tcp.accept();
                Thread.startVirtualThread(() -> servePlayer(socket));
            }
        } finally {
            http.stop(0);
        }
    }

    private static void servePlayer(Socket socket) {
        Player player = null;
        try (socket;
             var input = new BufferedReader(new InputStreamReader(
                     socket.getInputStream(), StandardCharsets.UTF_8));
             var output = new PrintWriter(new OutputStreamWriter(
                     socket.getOutputStream(), StandardCharsets.UTF_8), true)) {
            player = new Player(output);

            // 第一行必须是 JOIN：携带所选难度（0/1/2）
            String firstLine = input.readLine();
            if (firstLine == null) {
                return;
            }
            JsonObject joinMessage = JsonParser.parseString(firstLine).getAsJsonObject();
            int difficulty = joinMessage.get("difficulty").getAsInt();
            if (!"JOIN".equals(joinMessage.get("type").getAsString())
                    || difficulty < 0 || difficulty > 2) {
                return;
            }
            player.difficulty = difficulty;
            join(player);

            String line;
            while ((line = input.readLine()) != null) {
                Match match = player.match;
                if (match != null) {
                    match.receive(player, JsonParser.parseString(line).getAsJsonObject());
                }
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("Player disconnected: " + e.getMessage());
        } finally {
            if (player != null) {
                leave(player);
            }
        }
    }

    /** 按难度配对：同难度队列里已有等待者则开局，否则进入该难度的等待队列 */
    private static synchronized void join(Player player) {
        Player other = WAITING.get(player.difficulty);

        if (other == null) {
            WAITING.put(player.difficulty, player);
            player.send("WAIT", 0, 0);
            System.out.println("Waiting: difficulty=" + player.difficulty);
            return;
        }

        WAITING.remove(player.difficulty);
        Match match = new Match(other, player);
        match.start();
        System.out.println("Match started: difficulty=" + player.difficulty);
    }

    private static synchronized void leave(Player player) {
        if (WAITING.get(player.difficulty) == player) {
            WAITING.remove(player.difficulty);
        }
        if (player.match != null) {
            player.match.disconnect(player);
        }
    }

    private static final class Player {
        final PrintWriter output;
        volatile Match match;
        int difficulty;
        int score;
        boolean dead;

        Player(PrintWriter output) {
            this.output = output;
        }

        synchronized void send(String type, int mine, int rival) {
            JsonObject message = new JsonObject();
            message.addProperty("type", type);
            message.addProperty("mine", mine);
            message.addProperty("rival", rival);
            output.println(message);
        }
    }

    private static final class Match {
        final Player first;
        final Player second;
        boolean finished;

        Match(Player first, Player second) {
            this.first = first;
            this.second = second;
        }

        synchronized void start() {
            first.match = this;
            second.match = this;
            first.send("START", 0, 0);
            second.send("START", 0, 0);
            System.out.println("Match started");
        }

        synchronized void receive(Player player, JsonObject message) {
            if (finished || player.dead) {
                return;
            }

            String type = message.get("type").getAsString();
            if (!type.equals("SCORE") && !type.equals("DEAD")) {
                return;
            }

            int score = message.get("score").getAsBigDecimal().intValueExact();
            if (score < player.score) {
                return;
            }

            Player other = opponent(player);
            player.score = score;
            player.dead = type.equals("DEAD");

            if (first.dead && second.dead) {
                finished = true;
                first.send("RESULT", first.score, second.score);
                second.send("RESULT", second.score, first.score);
                System.out.printf("Match finished: %d vs %d%n", first.score, second.score);
            } else {
                other.send("STATE", other.score, player.score);
            }
        }

        synchronized void disconnect(Player player) {
            if (!finished) {
                finished = true;
                opponent(player).send("PEER_LEFT", 0, 0);
            }
        }

        private Player opponent(Player player) {
            return player == first ? second : first;
        }
    }

    private static void handleRanks(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                switch (exchange.getRequestMethod()) {
                    case "POST" -> {
                        byte[] bytes = exchange.getRequestBody().readNBytes(4097);
                        if (bytes.length > 4096) {
                            reply(exchange, 413, "{\"error\":\"body too large\"}");
                            return;
                        }

                        JsonObject item = JsonParser.parseString(
                                new String(bytes, StandardCharsets.UTF_8)
                        ).getAsJsonObject();

                        String id = UUID.fromString(item.get("id").getAsString()).toString();
                        String name = item.get("name").getAsString().trim();
                        int score = item.get("score").getAsBigDecimal().intValueExact();
                        int difficulty = item.get("difficulty").getAsInt();

                        if (name.isEmpty() || name.length() > 24 || score < 0
                                || difficulty < 0 || difficulty > 2) {
                            throw new IllegalArgumentException("invalid record");
                        }

                        insertRank(id, difficulty, name, score);
                        reply(exchange, 200, "{\"ok\":true}");
                    }

                    case "GET" -> {
                        // ?difficulty=0/1/2，缺省 0（简单）
                        String query = exchange.getRequestURI().getQuery();
                        int difficulty = 0;
                        if (query != null) {
                            for (String pair : query.split("&")) {
                                String[] kv = pair.split("=", 2);
                                if (kv.length == 2 && "difficulty".equals(kv[0])) {
                                    difficulty = Integer.parseInt(kv[1]);
                                }
                            }
                        }
                        if (difficulty < 0 || difficulty > 2) {
                            throw new IllegalArgumentException("invalid difficulty");
                        }
                        reply(exchange, 200, GSON.toJson(readRanks(difficulty)));
                    }

                    default -> {
                        exchange.getResponseHeaders().set("Allow", "GET, POST");
                        reply(exchange, 405, "{\"error\":\"method not allowed\"}");
                    }
                }
            } catch (RuntimeException e) {
                reply(exchange, 400, "{\"error\":\"invalid record\"}");
            } catch (SQLException e) {
                System.err.println("Ranking storage failed: " + e.getMessage());
                reply(exchange, 500, "{\"error\":\"storage failed\"}");
            }
        }
    }

    private static synchronized void insertRank(String id, int difficulty,
                                                String name, int score)
            throws SQLException {
        try (var db = DriverManager.getConnection(DB);
             var statement = db.prepareStatement(
                     "INSERT OR IGNORE INTO ranks(id, difficulty, name, score) VALUES (?, ?, ?, ?)")) {
            statement.setString(1, id);
            statement.setInt(2, difficulty);
            statement.setString(3, name);
            statement.setInt(4, score);
            statement.executeUpdate();
        }
    }

    private record Rank(String name, int score) {}

    private static synchronized List<Rank> readRanks(int difficulty) throws SQLException {
        List<Rank> ranks = new ArrayList<>();
        try (var db = DriverManager.getConnection(DB);
             var statement = db.prepareStatement(
                     "SELECT name, score FROM ranks WHERE difficulty=? "
                             + "ORDER BY score DESC, rowid LIMIT 20")) {
            statement.setInt(1, difficulty);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    ranks.add(new Rank(rows.getString("name"), rows.getInt("score")));
                }
            }
        }
        return ranks;
    }

    private static void reply(HttpExchange exchange, int status, String json)
            throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }
}