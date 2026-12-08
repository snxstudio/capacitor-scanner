package com.snxstudio.scanner;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.List;
import org.json.JSONException;
import zxingcpp.BarcodeReader;

@CapacitorPlugin(name = "Scanner", permissions = { @Permission(strings = { Manifest.permission.CAMERA }, alias = "camera") })
public class ScannerPlugin extends Plugin {

    @PluginMethod
    public void scan(PluginCall call) {
        if (getPermissionState("camera") != PermissionState.GRANTED) {
            requestPermissionForAlias("camera", call, "onCameraPermission");
            return;
        }
        String[] formats;
        String[] expected;
        try {
            List<String> format_list = call.getArray("formats", new JSArray()).toList();
            formats = format_list.toArray(new String[0]);
            for (String format : formats) BarcodeReader.Format.valueOf(format);
            JSArray expected_array = call.getArray("expected");
            expected = expected_array == null ? null : expected_array.<String>toList().toArray(new String[0]);
        } catch (JSONException | IllegalArgumentException e) {
            call.reject("Unknown barcode format or bad option: " + e.getMessage(), "invalid_format");
            return;
        }
        boolean continuous = call.getBoolean("continuous", false);
        if (continuous) {
            ScannerActivity.on_scan = result -> notifyListeners("scan", result);
        }
        Intent intent = new Intent(getContext(), ScannerActivity.class);
        intent.putExtra("hint", call.getString("hint", "Point at a barcode"));
        intent.putExtra("formats", formats);
        intent.putExtra("expected", expected);
        intent.putExtra("continuous", continuous);
        startActivityForResult(call, intent, "onScanned");
    }

    @PermissionCallback
    private void onCameraPermission(PluginCall call) {
        if (getPermissionState("camera") == PermissionState.GRANTED) scan(call);
        else call.reject("Camera permission denied", "permission_denied");
    }

    @ActivityCallback
    private void onScanned(PluginCall call, ActivityResult result) {
        ScannerActivity.on_scan = null;
        if (call == null) return;
        Intent data = result.getData();
        String[] codes = data == null ? new String[0] : data.getStringArrayExtra("codes");
        String[] formats = data == null ? new String[0] : data.getStringArrayExtra("formats");
        boolean[] matched = data == null ? new boolean[0] : data.getBooleanArrayExtra("matched");
        boolean has_expected = call.getArray("expected") != null;
        JSArray scans = new JSArray();
        JSObject first = null;
        for (int i = 0; i < codes.length; i++) {
            JSObject scan = new JSObject();
            scan.put("code", codes[i]);
            scan.put("format", formats[i]);
            if (has_expected) scan.put("matched", matched[i]);
            scans.put(scan);
            if (first == null) first = scan;
        }
        if (call.getBoolean("continuous", false)) {
            JSObject ret = new JSObject();
            ret.put("scans", scans);
            call.resolve(ret);
        } else if (result.getResultCode() != Activity.RESULT_OK || first == null) {
            call.reject("User cancelled", "cancelled");
        } else {
            call.resolve(first);
        }
    }
}
