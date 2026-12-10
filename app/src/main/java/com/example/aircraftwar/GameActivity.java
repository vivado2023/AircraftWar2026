package com.example.aircraftwar;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;

import com.example.aircraftwar.music.GameAudio;
import com.example.aircraftwar.ranking.RankingService;
import com.example.aircraftwar.ranking.ScoreRecord;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

import com.example.aircraftwar.application.BaseGame;
import com.example.aircraftwar.application.EasyGame;
import com.example.aircraftwar.application.HardGame;
import com.example.aircraftwar.application.NormalGame;

import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

import com.example.aircraftwar.network.BattleClient;
import com.example.aircraftwar.network.CloudRanks;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

public class GameActivity extends AppCompatActivity {

    public static final String EXTRA_DIFFICULTY = "difficulty";
    public static final String EXTRA_AUDIO_ENABLED = "audio_enabled";

    public static final String EXTRA_BATTLE_HOST = "battle_host";

    private String battleHost;
    private BattleClient battle;
    private Integer rivalFinalScore;
    private final String uploadId = UUID.randomUUID().toString();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private BaseGame gameView;
    private GameAudio audio;

    private boolean resumed;
    private boolean resultShown;
    private Integer finalScore;
    private int difficulty = ScoreRecord.DIFFICULTY_EASY;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        battleHost = getIntent().getStringExtra(EXTRA_BATTLE_HOST);
        if (battleHost == null) {
            startGame();
            return;
        }

        // 联机模式：难度随 Intent 传入，连上后按难度配对
        difficulty = getIntent().getIntExtra(EXTRA_DIFFICULTY, ScoreRecord.DIFFICULTY_EASY);

        TextView waiting = new TextView(this);
        waiting.setGravity(Gravity.CENTER);
        waiting.setTextSize(22);
        waiting.setText("难度：" + difficultyName(difficulty)
                + "\n正在连接，等待第二位玩家…");
        setContentView(waiting);

        battle = new BattleClient();
        battle.connect(
                battleHost,
                difficulty,
                message -> mainHandler.post(() -> handleBattleMessage(message)),
                () -> mainHandler.post(() -> endDisconnected("连接已断开"))
        );
    }

    private static String difficultyName(int difficulty) {
        switch (difficulty) {
            case ScoreRecord.DIFFICULTY_NORMAL:
                return "普通";
            case ScoreRecord.DIFFICULTY_HARD:
                return "困难";
            case ScoreRecord.DIFFICULTY_EASY:
            default:
                return "简单";
        }
    }

    private void startGame(){
        difficulty = getIntent().getIntExtra(EXTRA_DIFFICULTY, ScoreRecord.DIFFICULTY_EASY);
        BaseGame game;
        switch (difficulty) {
            case 1:
                game = new NormalGame(this);
                break;
            case 2:
                game = new HardGame(this);
                break;
            default:
                game = new EasyGame(this);
                break;
        }

        boolean audioEnabled = getIntent().getBooleanExtra(EXTRA_AUDIO_ENABLED, true);
        if (audioEnabled) {
            audio = new GameAudio(this);
        }

        gameView = game;
        if (battle != null) {
            gameView.setOpponentScore(0);
        }
        gameView.setEventListener((event, score) ->
                mainHandler.post(() -> handleGameEvent(event, score)));

        setContentView(gameView);
        if (audio != null) {
            audio.setForeground(resumed);
        }
    }

    private void handleGameEvent(BaseGame.GameEvent event, int score) {
        if (isFinishing() || isDestroyed()) {
            return;
        }

        switch (event) {
            case SCORE_CHANGED:
                if (battle != null) {
                    battle.sendScore(score, false);
                }
                break;
            case BULLET_HIT:
                if (audio != null) {
                    audio.playHit();
                }
                break;
            case BOMB:
                if (audio != null) {
                    audio.playBomb();
                }
                break;
            case SUPPLY:
                if (audio != null) {
                    audio.playSupply();
                }
                break;
            case BOSS_STARTED:
            case BOSS_ENDED:
                if (audio != null) {
                    audio.setBossActive(event == BaseGame.GameEvent.BOSS_STARTED);
                }
                break;
            case GAME_OVER:
                finalScore = score;
                if (audio != null) {
                    audio.finishGame();
                }
                if (battle != null) {
                    battle.sendScore(score, true);
                } else {
                    showResultIfReady();
                }
                break;
        }
    }

    private void showResultIfReady() {
        if (battle != null && rivalFinalScore == null) {
            return;
        }

        if (!resumed || resultShown || finalScore == null || isFinishing()) {
            return;
        }

        resultShown = true;
        if (battle != null) {
            int result = Integer.compare(finalScore, rivalFinalScore);
            String outcome = result > 0 ? "胜利" : result < 0 ? "失败" : "平局";

            new AlertDialog.Builder(this)
                    .setTitle("对战结束 · " + outcome)
                    .setMessage("我方 " + finalScore + " 分\n对方 " + rivalFinalScore + " 分")
                    .setPositiveButton("上传云榜", (dialog, which) -> askUpload("Player"))
                    .setNegativeButton("返回菜单", (dialog, which) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("游戏结束")
                .setMessage("本局得分：" + finalScore)
                .setPositiveButton("保存并查看排行", (dialog, which) -> showSaveScoreDialog())
                .setNegativeButton("返回菜单", (dialog, which) -> finish())
                .setCancelable(false)
                .show();
    }

    /** 实验四：游戏结束输入玩家名，成绩存入排行榜（SQLite），并跳转排行榜页 */
    private void showSaveScoreDialog() {
        if (finalScore == null || isFinishing()) {
            return;
        }

        EditText input = new EditText(this);
        input.setHint("输入玩家姓名");
        input.setText("Player");
        input.setSelectAllOnFocus(true);

        new AlertDialog.Builder(this)
                .setTitle("保存成绩")
                .setView(input)
                .setPositiveButton("保存", (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        name = "Player";
                    }
                    new RankingService(this).addScore(difficulty, name, finalScore);
                    Intent intent = new Intent(this, RankingActivity.class);
                    intent.putExtra(RankingActivity.EXTRA_DIFFICULTY, difficulty);
                    startActivity(intent);
                    finish();
                })
                .setNegativeButton("取消", (dialog, which) -> finish())
                .setCancelable(false)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (audio != null) {
            audio.setForeground(true);
        }
        showResultIfReady();
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (audio != null) {
            audio.setForeground(false);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (battle != null) {
            battle.close();
        }

        if (gameView != null) {
            gameView.setEventListener(null);
        }
        mainHandler.removeCallbacksAndMessages(null);
        if (audio != null) {
            audio.release();
            audio = null;
        }
        super.onDestroy();
    }

    private void handleBattleMessage(JSONObject message) {
        if (isFinishing() || isDestroyed()) {
            return;
        }

        switch (message.optString("type")) {
            case "START":
                if (gameView == null) {
                    startGame();
                }
                break;
            case "STATE":
                if (gameView != null) {
                    gameView.setOpponentScore(message.optInt("rival"));
                }
                break;
            case "RESULT":
                finalScore = message.optInt("mine");
                rivalFinalScore = message.optInt("rival");
                if (gameView != null) {
                    gameView.setOpponentScore(rivalFinalScore);
                }
                showResultIfReady();
                break;
            case "PEER_LEFT":
                endDisconnected("对手已离开，对战结束");
                break;
        }
    }

    private void endDisconnected(String message) {
        if (!isFinishing() && !isDestroyed() && rivalFinalScore == null) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void askUpload(String previousName) {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setText(previousName);
        input.setSelectAllOnFocus(true);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("上传本局成绩")
                .setView(input)
                .setPositiveButton("上传", null)
                .setNegativeButton("返回菜单", (item, which) -> finish())
                .setCancelable(false)
                .create();

        dialog.setOnShowListener(ignored ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty() || name.length() > 24) {
                        input.setError("请输入 1 到 24 个字符");
                        return;
                    }

                    JSONObject row = new JSONObject();
                    try {
                        row.put("id", uploadId);
                        row.put("difficulty", difficulty);
                        row.put("name", name);
                        row.put("score", finalScore);
                    } catch (JSONException e) {
                        input.setError("成绩生成失败");
                        return;
                    }

                    view.setEnabled(false);
                    CloudRanks.request(this, battleHost, difficulty, row, response -> {
                        dialog.dismiss();
                        Toast.makeText(this, "已上传云排行榜", Toast.LENGTH_SHORT).show();
                        finish();
                    }, error -> {
                        view.setEnabled(true);
                        Toast.makeText(this, "上传失败：" + error, Toast.LENGTH_LONG).show();
                    });
                }));

        dialog.show();
    }
}