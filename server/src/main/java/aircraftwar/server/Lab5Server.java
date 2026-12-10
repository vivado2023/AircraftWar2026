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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;

public final class Lab5Server {
    private static final Gson GSON = new Gson();
    private static final String DB = "jdbc:sqlite:data/ranks.db";
    private static Player waiting;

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
        }

        HttpServer http = HttpServer.create(new InetSocketAddress(18080), 0);
        http.createContext("/api/ranks", Lab5Server::handleRanks);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        try (ServerSocket tcp = new ServerSocket(8888)) {
            http.start();
            System.out.println("Battle TCP :8888 | Ranking HTTP :18080");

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

    private static synchronized void join(Player player) {
        if (waiting == null) {
            waiting = player;
            player.send("WAIT", 0, 0);
            return;
        }

        Player first = waiting;
        waiting = null;
        Match match = new Match(first, player);
        match.start();
    }

    private static synchronized void leave(Player player) {
        if (waiting == player) {
            waiting = null;
        }
        if (player.match != null) {
            player.match.disconnect(player);
        }
    }

    private static final class Player {
        final PrintWriter output;
        volatile Match match;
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

                        if (name.isEmpty() || name.length() > 24 || score < 0) {
                            throw new IllegalArgumentException("invalid record");
                        }

                        insertRank(id, name, score);
                        reply(exchange, 200, "{\"ok\":true}");
                    }

                    case "GET" -> reply(exchange, 200, GSON.toJson(readRanks()));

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

    private static synchronized void insertRank(String id, String name, int score)
            throws SQLException {
        try (var db = DriverManager.getConnection(DB);
             var statement = db.prepareStatement(
                     "INSERT OR IGNORE INTO ranks(id, name, score) VALUES (?, ?, ?)")) {
            statement.setString(1, id);
            statement.setString(2, name);
            statement.setInt(3, score);
            statement.executeUpdate();
        }
    }

    private record Rank(String name, int score) {}

    private static synchronized List<Rank> readRanks() throws SQLException {
        List<Rank> ranks = new ArrayList<>();
        try (var db = DriverManager.getConnection(DB);
             var statement = db.prepareStatement(
                     "SELECT name, score FROM ranks ORDER BY score DESC, rowid LIMIT 20");
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                ranks.add(new Rank(rows.getString("name"), rows.getInt("score")));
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