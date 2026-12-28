package com.nimbus.ai.spike.npu;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Runs the answers named in the start intent and writes each result to result.txt. */
public class MainActivity extends Activity {
    private static Thread running;
    private TextView text;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        text = new TextView(this);
        text.setTextIsSelectable(true);
        text.setPadding(40, 120, 40, 40);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        setContentView(scroll);
        if (running != null && running.isAlive()) return;
        String prompts = extra("prompts", "json");
        int opens = getIntent().getIntExtra("opens", 1), rounds = getIntent().getIntExtra("rounds", 1), limit = getIntent().getIntExtra("limit", 200);
        String context = extra("context", "4096");
        running = new Thread(() -> run(prompts.split(","), opens, rounds, limit, context), "npu");
        running.start();
    }

    private String extra(String name, String other) {
        String v = getIntent().getStringExtra(name);
        return v == null ? other : v;
    }

    private void run(String[] prompts, int opens, int rounds, int limit, String context) {
        File dir = getExternalFilesDir(null);
        try (FileOutputStream out = new FileOutputStream(new File(dir, "result.txt"))) {
            for (int o = 0; o < opens; o++) {
                long t = System.nanoTime();
                long engine = Engine.open(new File(dir, "gemma-4-e2b-it-npu.gguf").getPath(), new File(dir, "gemma-4-e2b-it-npu-mtp.gguf").getPath(), context);
                line(out, "open " + o + " " + (engine == 0 ? "FAILED" : "ok") + " " + (System.nanoTime() - t) / 1_000_000 + " ms");
                if (engine == 0) break;
                for (int r = 0; r < rounds; r++) for (String p : prompts) {
                    String prompt = new String(Files.readAllBytes(new File(dir, "p_" + p + ".txt").toPath()), StandardCharsets.UTF_8);
                    String answer = new String(Engine.write(engine, prompt, limit), StandardCharsets.UTF_8);
                    int cut = answer.indexOf('\n');
                    line(out, "answer " + o + "." + r + " " + p + " " + (cut < 0 ? answer : answer.substring(0, cut)) + " hash " + Integer.toHexString(answer.substring(cut + 1).hashCode()));
                    Files.write(new File(dir, "answer_" + p + ".txt").toPath(), answer.substring(cut + 1).getBytes(StandardCharsets.UTF_8));
                }
                Engine.close(engine);
                line(out, "closed " + o);
            }
            line(out, "END");
        } catch (Throwable e) {
            android.util.Log.e("NpuEngine", "failed", e);
        }
    }

    private void line(FileOutputStream out, String s) throws java.io.IOException {
        out.write((s + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        runOnUiThread(() -> text.append(s + "\n"));
    }
}
