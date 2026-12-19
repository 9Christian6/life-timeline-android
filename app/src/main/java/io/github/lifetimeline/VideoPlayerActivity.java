package io.github.lifetimeline;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

public final class VideoPlayerActivity extends Activity {
    private VideoView video;
    private MediaController controls;
    private boolean ready;
    private boolean foreground;
    private boolean resumePlayback = true;
    private int position;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Uri uri = getIntent().getData();
        if (uri == null || !"content".equals(uri.getScheme())) {
            finish();
            return;
        }
        if (state != null) {
            position = state.getInt("position");
            resumePlayback = state.getBoolean("playing");
        }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        var toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(0xff171917);
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));

        var back = new Button(this);
        back.setText("Back");
        back.setAllCaps(false);
        back.setOnClickListener(view -> finish());
        toolbar.addView(back, new LinearLayout.LayoutParams(-2, -2));

        var title = new TextView(this);
        title.setText(getIntent().getStringExtra(Intent.EXTRA_TITLE));
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(8), 0, dp(12), 0);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        var stage = new FrameLayout(this);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        video = new VideoView(this);
        video.setContentDescription("Video");
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        var progress = new ProgressBar(this);
        progress.setContentDescription("Opening video");
        stage.addView(progress, new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER));
        setContentView(root);

        controls = new MediaController(this);
        video.setMediaController(controls);
        video.setOnPreparedListener(player -> {
            ready = true;
            progress.setVisibility(View.GONE);
            if (position > 0) video.seekTo(position);
            if (foreground && resumePlayback) video.start();
            if (foreground) controls.show();
        });
        video.setOnCompletionListener(player -> {
            resumePlayback = false;
            controls.show(0);
        });
        video.setOnErrorListener((player, what, extra) -> {
            ready = false;
            progress.setVisibility(View.GONE);
            controls.hide();
            var fallback = new Button(this);
            fallback.setText("Open original in another player");
            fallback.setAllCaps(false);
            fallback.setOnClickListener(view -> openOriginal(uri));
            stage.addView(fallback, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            return true;
        });
        video.setVideoURI(uri);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void openOriginal(Uri uri) {
        var open = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, getIntent().getType())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(open);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "No other video player is installed.", Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if (ready && resumePlayback) video.start();
    }

    @Override protected void onPause() {
        foreground = false;
        if (ready) {
            position = video.getCurrentPosition();
            resumePlayback = video.isPlaying();
            video.pause();
        }
        if (controls != null) controls.hide();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("position", ready ? video.getCurrentPosition() : position);
        state.putBoolean("playing", ready && foreground ? video.isPlaying() : resumePlayback);
    }

    @Override protected void onDestroy() {
        if (video != null) video.stopPlayback();
        super.onDestroy();
    }
}
