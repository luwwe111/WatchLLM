package com.example.watchllm;

import android.content.Context;
import android.app.Activity;
import android.os.Bundle;
import android.os.PowerManager;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 最小离线推理外壳：把 llama-cli 打包成 nativeLibraryDir 里的 libllama-cli.so，
 * 通过 ProcessBuilder 直接拉起单轮推理，只把生成的正文刷到圆屏界面。
 *
 * 不联网、不申请存储权限、不写 JNI、不起 HTTP 服务。
 */
public class MainActivity extends Activity {

    private EditText input;
    private TextView output;
    private ScrollView scroll;
    private Button send;
    private File libDir;
    private File exe;
    private File model;
    private boolean busy = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        input = findViewById(R.id.input);
        output = findViewById(R.id.output);
        scroll = findViewById(R.id.scroll);
        send = findViewById(R.id.send);

        // getApplicationInfo().nativeLibraryDir = /data/app/<包名>/lib/<abi>/
        libDir = new File(getApplicationInfo().nativeLibraryDir);
        exe = new File(libDir, "libllama-cli.so");
        // 模型放在 App 内部私有目录：/data/data/com.example.watchllm/files/model.gguf
        model = new File(getFilesDir(), "model.gguf");

        if (!exe.exists()) {
            append("[启动失败] 缺 libllama-cli.so —— 检查 jniLibs/armeabi-v7a/");
            send.setEnabled(false);
            return;
        }
        if (!model.exists()) {
            append("[启动失败] 缺 model.gguf —— 模型在 files/ 目录下");
            send.setEnabled(false);
            return;
        }
        append("就绪。输入一句话，点发送。\n");

        send.setOnClickListener(v -> doSend());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                        && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                doSend();
                return true;
            }
            return false;
        });
    }

    private void doSend() {
        if (busy) return;
        String prompt = input.getText().toString().trim();
        if (prompt.length() == 0) return;
        runInference(prompt);
    }

    /**
     * llama.cpp 把 LOG 和正文挤在同一行，例如：
     *   你好[1796479930] eval: [":18645, ":250 ...
     * 这里把任意位置的 [Unix时间戳] 及其后面全部切掉，只留前面的正文。
     */
    private static String stripLogs(String s) {
        if (s == null) return "";
        int cut = s.indexOf("llama_print_timings");
        if (cut < 0) cut = s.indexOf("Log end");
        if (cut < 0) cut = s.indexOf("Log start");
        if (cut >= 0) s = s.substring(0, cut);

        int n = s.length();
        for (int i = 0; i < n; i++) {
            if (s.charAt(i) == '[') {
                int j = i + 1;
                while (j < n && s.charAt(j) >= '0' && s.charAt(j) <= '9') j++;
                // [后面必须紧跟纯数字 + ]，避免误伤 eval: [":18645 这类候选表
                if (j > i + 1 && j < n && s.charAt(j) == ']') {
                    s = s.substring(0, i);
                    break;
                }
            }
        }
        return s;
    }

    /** llama.cpp 的采样参数 / sampler chain / 日志，一律不进界面 */
    private static boolean isNoise(String s) {
        String t = s.trim();
        if (t.isEmpty()) return true;
        String low = t.toLowerCase();

        if (low.contains("endoftext")) return true;
        if (low.startsWith("failed to open logfile")) return true;
        if (low.startsWith("repeat_last_n") || low.startsWith("repeat_penalty")
                || low.startsWith("frequency_penalty") || low.startsWith("presence_penalty")
                || low.startsWith("top_k") || low.startsWith("tfs_z")
                || low.startsWith("top_p") || low.startsWith("min_p")
                || low.startsWith("typical_p") || low.startsWith("temp")
                || low.startsWith("mirostat") || low.startsWith("cfg ->")
                || low.startsWith("->") || low.equals("temperature")) return true;

        return t.startsWith("llama_")
            || t.startsWith("ggml_")
            || t.startsWith("print_info")
            || t.startsWith("load_tensors")
            || t.startsWith("system_info")
            || t.startsWith("Log start")
            || t.startsWith("Log end")
            || t.startsWith("build:")
            || t.startsWith("main:")
            || t.startsWith("sampler")
            || t.startsWith("generate:")
            || t.startsWith("llama_print_timings");
    }

    private void runInference(final String prompt) {
        busy = true;
        send.setEnabled(false);
        append("▸ " + prompt);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        final PowerManager.WakeLock wl =
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "watchllm:infer");
        wl.acquire(120 * 1000L);

        new Thread(() -> {
            try {
                List<String> cmd = new ArrayList<>();
                cmd.add(exe.getAbsolutePath());
                cmd.add("-m");   cmd.add(model.getAbsolutePath());
                cmd.add("-p");   cmd.add(prompt);
                cmd.add("-n");   cmd.add("64");
                cmd.add("-c");   cmd.add("256");
                cmd.add("-t");   cmd.add("2");

                ProcessBuilder pb = new ProcessBuilder(cmd);
                // 关键：工作目录必须是可写的私有目录。
                // 之前指向 libDir（只读），llama.cpp 打不开 main.log 就把全部 LOG 降级到 stderr 刷屏。
                pb.directory(getFilesDir());
                // 动态链接全靠它找 libllama.so / libggml*.so，绝对别删
                pb.environment().put("LD_LIBRARY_PATH", libDir.getAbsolutePath());
                pb.redirectErrorStream(true);

                Process proc = pb.start();
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), "UTF-8"));
                final int[] bodyLen = {0};
                final boolean[] echoSkipped = {false};
                String line;
                while ((line = br.readLine()) != null) {
                    String body = stripLogs(line);
                    if (isNoise(body)) continue;
                    // llama-cli 会把 prompt 回显一次，跳过它，只留续写正文
                    if (!echoSkipped[0] && body.trim().equals(prompt)) {
                        echoSkipped[0] = true;
                        continue;
                    }
                    bodyLen[0] += body.trim().length();
                    final String s = body;
                    runOnUiThread(() -> append(s));
                }
                br.close();

                final int code = proc.waitFor();
                if (code != 0) {
                    runOnUiThread(() -> append("[异常退出 " + code + "]"));
                } else if (bodyLen[0] == 0) {
                    runOnUiThread(() -> append("(本轮未提取到正文：试试发 hi，或换 chat 模型)"));
                }
            } catch (final Exception e) {
                runOnUiThread(() -> append("[启动失败] " + e.toString()));
            } finally {
                if (wl.isHeld()) wl.release();
                runOnUiThread(() -> {
                    busy = false;
                    send.setEnabled(true);
                });
            }
        }, "llama-infer").start();
    }

    private void append(String s) {
        output.append(s + "\n");
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }
}
