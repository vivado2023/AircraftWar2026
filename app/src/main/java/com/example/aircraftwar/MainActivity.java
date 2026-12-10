package com.example.aircraftwar;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import android.content.pm.PackageManager;
import android.os.Build;
import android.widget.EditText;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;

import com.example.aircraftwar.network.CloudRanks;

public class MainActivity extends AppCompatActivity {

    private SwitchCompat audioSwitch;

    private static final String LAN_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK";
    private Runnable pendingNetworkAction;

    private final ActivityResultLauncher<String> lanPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                Runnable action = pendingNetworkAction;
                pendingNetworkAction = null;
                if (granted && action != null) {
                    action.run();
                } else if (!granted) {
                    Toast.makeText(this, "请允许访问局域网后再连接", Toast.LENGTH_LONG).show();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        audioSwitch = findViewById(R.id.switch_audio);

        findViewById(R.id.btn_easy).setOnClickListener(view -> openGame(0));
        findViewById(R.id.btn_normal).setOnClickListener(view -> openGame(1));
        findViewById(R.id.btn_hard).setOnClickListener(view -> openGame(2));
        findViewById(R.id.btn_rank).setOnClickListener(view ->
                startActivity(new Intent(this, RankingActivity.class)));
        findViewById(R.id.btn_battle).setOnClickListener(view -> chooseServer(true));
        findViewById(R.id.btn_cloud_rank).setOnClickListener(view -> chooseServer(false));
    }

    /** 弹出难度选择（简单/普通/困难），选定后回调 */
    private void chooseDifficulty(java.util.function.IntConsumer onChosen) {
        String[] names = {"简单模式", "普通模式", "困难模式"};
        new AlertDialog.Builder(this)
                .setTitle("选择难度")
                .setItems(names, (dialog, which) -> onChosen.accept(which))
                .show();
    }

    private void openGame(int difficulty) {
        Intent intent = new Intent(this, GameActivity.class);
        intent.putExtra(GameActivity.EXTRA_DIFFICULTY, difficulty);
        intent.putExtra(GameActivity.EXTRA_AUDIO_ENABLED, audioSwitch.isChecked());
        startActivity(intent);
    }

    private void chooseServer(boolean battle) {
        var preferences = getSharedPreferences("lab5", MODE_PRIVATE);
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("服务端 IP");
        input.setText(preferences.getString("host", "10.0.2.2"));
        input.setSelectAllOnFocus(true);

        new AlertDialog.Builder(this)
                .setTitle(battle ? "连接对战服务器" : "连接云排行榜")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("连接", (dialog, which) -> {
                    String host = input.getText().toString().trim();
                    if (!host.matches("[A-Za-z0-9.-]+")) {
                        Toast.makeText(this, "请输入 IP 或主机名，端口由程序填写",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    preferences.edit().putString("host", host).apply();

                    Runnable action = () -> {
                        // 实验六扩展：联机与云排行榜都先选难度，
                        // 服务器按难度配对/分区存储
                        chooseDifficulty(difficulty -> {
                            if (battle) {
                                Intent intent = new Intent(this, GameActivity.class);
                                intent.putExtra(GameActivity.EXTRA_BATTLE_HOST, host);
                                intent.putExtra(GameActivity.EXTRA_DIFFICULTY, difficulty);
                                intent.putExtra(GameActivity.EXTRA_AUDIO_ENABLED, audioSwitch.isChecked());
                                startActivity(intent);
                            } else {
                                CloudRanks.show(this, host, difficulty);
                            }
                        });
                    };

                    if (Build.VERSION.SDK_INT >= 37
                            && checkSelfPermission(LAN_PERMISSION)
                            != PackageManager.PERMISSION_GRANTED) {
                        pendingNetworkAction = action;
                        lanPermission.launch(LAN_PERMISSION);
                    } else {
                        action.run();
                    }
                })
                .show();
    }
}