package com.snxstudio.scanner;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import androidx.activity.ComponentActivity;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.TorchState;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.view.CameraController;
import androidx.camera.view.LifecycleCameraController;
import androidx.camera.view.PreviewView;
import java.nio.ByteBuffer;
import com.getcapacitor.JSObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import zxingcpp.BarcodeReader;

public class ScannerActivity extends ComponentActivity {

    static final float BOX_LEFT = 0.08f;
    static final float BOX_RIGHT = 0.92f;
    static final float BOX_TOP = 0.36f;
    static final float BOX_BOTTOM = 0.56f;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final BarcodeReader reader = new BarcodeReader();
    private final HashMap<String, ArrayDeque<Long>> seen = new HashMap<>();
    private volatile Matrix sensor_to_view;
    private volatile boolean done;
    private boolean smooth_first;
    private byte[] gray = new byte[0];
    private int[] pixels = new int[0];
    private ToneGenerator beep;
    private int volume_before = -1;
    private Overlay overlay;
    private boolean continuous;
    private HashSet<String> expected;
    private final HashSet<String> accepted = new HashSet<>();
    private final ArrayList<String> codes = new ArrayList<>();
    private final ArrayList<String> formats = new ArrayList<>();
    private final ArrayList<Boolean> matches = new ArrayList<>();
    static Consumer<JSObject> on_scan;

    static class Overlay extends View {
        long flash_at;
        int flash_rgb;
        String hint = "";
        final RectF box = new RectF();
        final Path outside = new Path();
        final Paint dim = new Paint();
        final Paint bracket = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint flash = new Paint();

        Overlay(Context context) {
            super(context);
            dim.setColor(0x73000000);
            bracket.setStyle(Paint.Style.STROKE);
            bracket.setStrokeWidth(10f);
            bracket.setStrokeCap(Paint.Cap.ROUND);
            text.setColor(Color.WHITE);
            text.setTextSize(44f);
            text.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            box.set(w * BOX_LEFT, h * BOX_TOP, w * BOX_RIGHT, h * BOX_BOTTOM);
            float f = 1f - Math.min(1f, (SystemClock.elapsedRealtime() - flash_at) / 350f);

            outside.rewind();
            outside.setFillType(Path.FillType.EVEN_ODD);
            outside.addRect(0f, 0f, w, h, Path.Direction.CW);
            outside.addRoundRect(box, 28f, 28f, Path.Direction.CW);
            canvas.drawPath(outside, dim);

            bracket.setColor(f > 0f ? flash_rgb : Color.WHITE);
            for (int corner = 0; corner < 4; corner++) {
                float x = corner % 2 == 0 ? box.left : box.right;
                float y = corner < 2 ? box.top : box.bottom;
                float dx = corner % 2 == 0 ? 1f : -1f;
                float dy = corner < 2 ? 1f : -1f;
                canvas.drawLine(x, y, x + dx * 64f, y, bracket);
                canvas.drawLine(x, y, x, y + dy * 64f, bracket);
            }
            canvas.drawText(hint, w / 2f, box.top - 40f, text);

            if (f > 0f) {
                flash.setColor(Color.argb((int) (110 * f), Color.red(flash_rgb), Color.green(flash_rgb), Color.blue(flash_rgb)));
                canvas.drawRect(0f, 0f, w, h, flash);
                postInvalidateOnAnimation();
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        PreviewView preview = new PreviewView(this);
        overlay = new Overlay(this);
        overlay.hint = getIntent().getStringExtra("hint");
        continuous = getIntent().getBooleanExtra("continuous", false);
        String[] expected_codes = getIntent().getStringArrayExtra("expected");
        if (expected_codes != null) expected = new HashSet<>(Arrays.asList(expected_codes));
        Button close = new Button(this);
        close.setText("Close");
        close.setOnClickListener(v -> finish());
        Button torch = new Button(this);
        torch.setText("Torch");
        FrameLayout root = new FrameLayout(this);
        root.setPadding(32, 32, 32, 32);
        root.addView(preview);
        root.addView(overlay);
        root.addView(close, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        root.addView(torch, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
        setContentView(root);

        BarcodeReader.Options options = reader.getOptions();
        EnumSet<BarcodeReader.Format> wanted = EnumSet.noneOf(BarcodeReader.Format.class);
        for (String name : getIntent().getStringArrayExtra("formats")) wanted.add(BarcodeReader.Format.valueOf(name));
        if (wanted.isEmpty()) {
            wanted = EnumSet.of(
                BarcodeReader.Format.CODE_128, BarcodeReader.Format.QR_CODE, BarcodeReader.Format.DATA_MATRIX,
                BarcodeReader.Format.EAN_13, BarcodeReader.Format.EAN_8, BarcodeReader.Format.UPC_A,
                BarcodeReader.Format.UPC_E, BarcodeReader.Format.CODE_39, BarcodeReader.Format.ITF,
                BarcodeReader.Format.CODABAR, BarcodeReader.Format.PDF_417
            );
        }
        options.setFormats(wanted);
        options.setTryHarder(true);
        options.setTryRotate(true);
        options.setTryInvert(false);
        options.setTryDownscale(false);
        reader.setOptions(options);

        beep = new ToneGenerator(AudioManager.STREAM_MUSIC, 100);
        Vibrator vibrator = getSystemService(Vibrator.class);

        LifecycleCameraController controller = new LifecycleCameraController(this);
        controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS);
        // long warehouse codes have about 350 bars, which need the full sensor resolution to stay readable
        controller.setImageAnalysisResolutionSelector(new ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            .build());
        torch.setOnClickListener(v -> {
            Integer state = controller.getTorchState().getValue();
            controller.enableTorch(state == null || state != TorchState.ON);
        });
        controller.setImageAnalysisAnalyzer(executor, new ImageAnalysis.Analyzer() {
            @Override
            public int getTargetCoordinateSystem() {
                return ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED;
            }

            @Override
            public void updateTransform(Matrix matrix) {
                sensor_to_view = matrix;
            }

            @Override
            public void analyze(ImageProxy image) {
                Matrix view_matrix = sensor_to_view;
                if (done || view_matrix == null || overlay.getWidth() == 0) {
                    image.close();
                    return;
                }
                Matrix view_to_buffer = new Matrix();
                view_matrix.invert(view_to_buffer);
                view_to_buffer.postConcat(image.getImageInfo().getSensorToBufferTransformMatrix());
                RectF box = new RectF(
                    overlay.getWidth() * BOX_LEFT, overlay.getHeight() * BOX_TOP,
                    overlay.getWidth() * BOX_RIGHT, overlay.getHeight() * BOX_BOTTOM
                );
                view_to_buffer.mapRect(box);
                Rect crop = new Rect();
                box.roundOut(crop);
                if (!crop.intersect(0, 0, image.getWidth(), image.getHeight())) {
                    image.close();
                    return;
                }
                image.setCropRect(crop);

                ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                int stride = image.getPlanes()[0].getRowStride();
                int rotation = image.getImageInfo().getRotationDegrees();
                int w = crop.width();
                int h = crop.height();

                // phone noise and sharpening break thin bars; a copy averaged along the bars often reads when the raw frame does not
                List<BarcodeReader.Result> results = smooth_first ? List.of() : reader.read(image);
                boolean smoothed = false;
                if (results.isEmpty()) {
                    long across_rows = 0;
                    long across_cols = 0;
                    for (int line = 1; line <= 7; line++) {
                        int y = crop.top + h * line / 8;
                        int x = crop.left + w * line / 8;
                        for (int i = crop.left; i < crop.right - 2; i++) {
                            across_rows += Math.abs((buffer.get(y * stride + i) & 0xFF) - (buffer.get(y * stride + i + 2) & 0xFF));
                        }
                        for (int j = crop.top; j < crop.bottom - 2; j++) {
                            across_cols += Math.abs((buffer.get(j * stride + x) & 0xFF) - (buffer.get((j + 2) * stride + x) & 0xFF));
                        }
                    }
                    boolean along_y = across_rows / (float) w >= across_cols / (float) h;

                    if (gray.length != w * h) {
                        gray = new byte[w * h];
                        pixels = new int[w * h];
                    }
                    for (int y = 0; y < h; y++) {
                        buffer.position((crop.top + y) * stride + crop.left);
                        buffer.get(gray, y * w, w);
                    }
                    buffer.rewind();
                    int step = along_y ? w : 1;
                    for (int line = 0; line < (along_y ? w : h); line++) {
                        int sum = 0;
                        for (int i = 0; i < (along_y ? h : w); i++) {
                            int at = along_y ? i * w + line : line * w + i;
                            sum += gray[at] & 0xFF;
                            if (i >= 15) sum -= gray[at - 15 * step] & 0xFF;
                            int v = sum / Math.min(i + 1, 15);
                            pixels[at] = Color.rgb(v, v, v);
                        }
                    }
                    results = reader.read(Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888), new Rect(), rotation);
                    smoothed = !results.isEmpty();
                    if (results.isEmpty() && smooth_first) results = reader.read(image);
                }
                smooth_first = smoothed;
                image.close();

                long now = SystemClock.elapsedRealtime();
                for (BarcodeReader.Result result : results) {
                    String code = result.getText();
                    if (code == null || code.isEmpty()) continue;
                    String name = result.getFormat().name();
                    String format = name.startsWith("ITF") ? "ITF" : name.startsWith("CODE_39") ? "CODE_39" : name;
                    ArrayDeque<Long> times = seen.computeIfAbsent(code, k -> new ArrayDeque<>());
                    times.addLast(now);
                    while (now - times.peekFirst() > 1500) times.removeFirst();
                    // wrong values show up in single frames, mostly on formats without a check digit and on short values
                    boolean weak = format.startsWith("ITF") || format.startsWith("CODABAR") || format.startsWith("CODE_39") || code.length() < 6;
                    if (times.size() < (weak ? 5 : 2) || !accepted.add(code)) continue;
                    boolean matched = expected == null || expected.contains(code);
                    if (!continuous) done = true;
                    runOnUiThread(() -> {
                        overlay.flash_at = SystemClock.elapsedRealtime();
                        overlay.flash_rgb = matched ? Color.rgb(46, 204, 113) : Color.rgb(231, 76, 60);
                        if (matched) {
                            beep.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
                            vibrator.vibrate(VibrationEffect.createOneShot(60, 255));
                        } else {
                            beep.startTone(ToneGenerator.TONE_SUP_ERROR, 400);
                            vibrator.vibrate(VibrationEffect.createWaveform(new long[] { 0, 150, 100, 150 }, new int[] { 0, 255, 0, 255 }, -1));
                        }
                        codes.add(code);
                        formats.add(format);
                        matches.add(matched);
                        boolean[] matched_array = new boolean[matches.size()];
                        for (int i = 0; i < matched_array.length; i++) matched_array[i] = matches.get(i);
                        setResult(RESULT_OK, new Intent()
                            .putExtra("codes", codes.toArray(new String[0]))
                            .putExtra("formats", formats.toArray(new String[0]))
                            .putExtra("matched", matched_array));
                        if (continuous) {
                            overlay.hint = codes.size() + " scanned" + (matched ? "" : " - last one not expected: " + code);
                            JSObject event = new JSObject();
                            event.put("code", code);
                            event.put("format", format);
                            if (expected != null) event.put("matched", matched);
                            if (on_scan != null) on_scan.accept(event);
                        } else {
                            overlay.postDelayed(ScannerActivity.this::finish, 350);
                        }
                        overlay.invalidate();
                    });
                    if (!continuous) break;
                }
            }
        });
        controller.bindToLifecycle(this);
        preview.setController(controller);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // warehouses are loud, so the beep plays at full media volume while the scanner is open
        AudioManager audio = getSystemService(AudioManager.class);
        volume_before = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (volume_before >= 0) getSystemService(AudioManager.class).setStreamVolume(AudioManager.STREAM_MUSIC, volume_before, 0);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdown();
        beep.release();
    }
}
