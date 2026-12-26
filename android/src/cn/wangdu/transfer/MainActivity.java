package cn.wangdu.transfer;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import javax.net.ssl.SSLException;
import java.io.*;
import java.net.*;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.security.GeneralSecurityException;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int SCAN = 1, PICK = 2, EXPORT = 4, BROWSE_INBOX = 6;
    static final int INK = 0xff202228, MUTED = 0xff5e626b, ACCENT = 0xff365fb6, BACK = 0xffeff0f2;
    static final int NAV_DARK = 0xff202228;
    private static final int PALE = 0xfff5f5f6, LINE = 0xffdcdddf, SELECTED = 0xffe8eef9, DISABLED = 0xff73767d;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile Peer peer;
    private volatile boolean destroyed;
    private boolean busy;
    private File pendingExport;
    private Host host;
    private Object hostToken;
    private ImageView qr;
    private LinearLayout inboxList;
    private Button startHost;
    private List<Peer.Entry> entries = Collections.emptyList();
    private LinearLayout joinPanel, fileList, qrTile, pinTile, shared, activity;
    private ScrollView transferPage, inboxPage;
    private Button transferTab, inboxTab;
    private boolean inboxOpen;
    private EditText invitation;
    private WifiManager.MulticastLock discoveryLock;
    private Button scan, connect, disconnect, upload, refresh, viewInbox;
    private TextView pairTitle, device, status, connectionState, percentage, sharedTitle, shortCode;
    private ProgressBar progress;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(BACK); getWindow().setNavigationBarColor(Build.VERSION.SDK_INT >= 26 ? BACK : NAV_DARK);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                (Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        LinearLayout screen = stack(); screen.setBackgroundColor(BACK); screen.setFocusableInTouchMode(true);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 35) screen.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
            v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard)); return insets;
        });
        brand(screen);
        LinearLayout tabs = row(); tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        tabs.setBackground(rounded(0xffe6e8ec, 12, 0));
        LinearLayout.LayoutParams tabsLayout = new LinearLayout.LayoutParams(-1, -2);
        tabsLayout.setMargins(dp(16), 0, dp(16), 0); screen.addView(tabs, tabsLayout);
        transferTab = button("传输", false); inboxTab = button("接收箱", false);
        tabs.addView(transferTab, new LinearLayout.LayoutParams(0, -2, 1));
        tabs.addView(inboxTab, new LinearLayout.LayoutParams(0, -2, 1));
        transferTab.setOnClickListener(v -> openPage(false)); inboxTab.setOnClickListener(v -> openPage(true));

        FrameLayout pages = new FrameLayout(this);
        screen.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        transferPage = scrollPage(pages); inboxPage = scrollPage(pages);
        LinearLayout page = pageContent(transferPage);
        LinearLayout pairing = card(page);
        pairTitle = section(pairing, "设备配对");
        device = label("", 14, MUTED, false); pairing.addView(device);
        startHost = button("开启连接", true); startHost.setOnClickListener(v -> chooseNetwork()); pairing.addView(startHost);

        pinTile = stack(); pinTile.setGravity(Gravity.CENTER_HORIZONTAL);
        pinTile.setPadding(dp(8), dp(4), dp(8), dp(4)); pinTile.setBackground(rounded(SELECTED, 10, 0));
        LinearLayout.LayoutParams pinLayout = new LinearLayout.LayoutParams(-1, -2); pinLayout.topMargin = dp(8);
        pairing.addView(pinTile, pinLayout);
        pinTile.addView(label("6 位配对码", 13, MUTED, true));
        shortCode = label("", 30, ACCENT, true); shortCode.setGravity(Gravity.CENTER);
        shortCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD); pinTile.addView(shortCode);

        qrTile = stack(); qrTile.setGravity(Gravity.CENTER_HORIZONTAL); qrTile.setPadding(0, dp(8), 0, 0);
        pairing.addView(qrTile, new LinearLayout.LayoutParams(-1, -2));
        qr = new ImageView(this); qr.setScaleType(ImageView.ScaleType.FIT_CENTER); qr.setContentDescription("设备配对二维码");
        qrTile.addView(qr, new LinearLayout.LayoutParams(-1, dp(172)));

        joinPanel = stack();
        LinearLayout.LayoutParams joinLayout = new LinearLayout.LayoutParams(-1, -2); joinLayout.topMargin = dp(16);
        pairing.addView(joinPanel, joinLayout);
        TextView joinLabel = label("加入对方设备", 15, INK, true); joinPanel.addView(joinLabel);
        LinearLayout codeRow = row();
        LinearLayout.LayoutParams codeLayout = new LinearLayout.LayoutParams(-1, -2); codeLayout.topMargin = dp(6); joinPanel.addView(codeRow, codeLayout);

        invitation = pairingInput("6 位配对码", InputType.TYPE_CLASS_NUMBER, 6);
        invitation.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        invitation.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_GO) return false;
            joinManually(); return true;
        });
        codeRow.addView(invitation, new LinearLayout.LayoutParams(0, -2, 1));
        connect = button("加入", false); connect.setOnClickListener(v -> joinManually());
        connect.setContentDescription("使用 6 位配对码加入");
        LinearLayout.LayoutParams connectLayout = new LinearLayout.LayoutParams(-2, -2);
        connectLayout.setMarginStart(dp(8)); codeRow.addView(connect, connectLayout);
        scan = button("扫码加入", false); scan.setOnClickListener(v -> startActivityForResult(new Intent(this, ScanActivity.class), SCAN));
        joinPanel.addView(scan);
        disconnect = button("断开连接", false); disconnect.setOnClickListener(v -> disconnect());
        LinearLayout.LayoutParams disconnectLayout = new LinearLayout.LayoutParams(-2, -2);
        disconnectLayout.topMargin = dp(6); disconnectLayout.gravity = Gravity.END; pairing.addView(disconnect, disconnectLayout);

        upload = button("选择文件发送", true); upload.setOnClickListener(v -> pick()); page.addView(upload);

        shared = card(page);
        LinearLayout sharedHeader = row(); shared.addView(sharedHeader);
        sharedTitle = label("本机共享", 17, INK, true);
        sharedHeader.addView(sharedTitle, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = button("刷新列表", false); refresh.setOnClickListener(v -> refresh());
        LinearLayout.LayoutParams refreshLayout = new LinearLayout.LayoutParams(-2, -2);
        refreshLayout.setMarginStart(dp(8)); sharedHeader.addView(refresh, refreshLayout);
        fileList = stack(); shared.addView(fileList);

        LinearLayout inbox = card(pageContent(inboxPage)); section(inbox, "本机接收箱");
        Button openInbox = button("打开接收箱文件夹", false);
        openInbox.setOnClickListener(v -> openInboxFolder()); inbox.addView(openInbox);
        inboxList = stack(); inbox.addView(inboxList);

        activity = stack(); activity.setBackground(rounded(Color.WHITE, 10, LINE));
        activity.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams activityLayout = new LinearLayout.LayoutParams(-1, -2);
        activityLayout.setMargins(dp(16), 0, dp(16), dp(10)); screen.addView(activity, activityLayout);
        LinearLayout meterHeading = row(); activity.addView(meterHeading);
        status = label("", 13, MUTED, false); status.setMaxLines(3); status.setEllipsize(TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        meterHeading.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        percentage = label("", 13, ACCENT, true);
        LinearLayout.LayoutParams percentLayout = new LinearLayout.LayoutParams(-2, -2);
        percentLayout.setMarginStart(dp(8)); meterHeading.addView(percentage, percentLayout);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(ACCENT)); progress.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
        activity.addView(progress, new LinearLayout.LayoutParams(-1, dp(8)));
        viewInbox = button("查看接收箱", false);
        viewInbox.setOnClickListener(v -> openPage(true));
        viewInbox.setVisibility(View.GONE); activity.addView(viewInbox);
        activity.setVisibility(View.GONE);

        setContentView(screen); screen.requestFocus();
        openPage(saved != null && saved.getBoolean("inboxOpen"));
        renderList(); renderInbox(); update();
        if (saved != null) show("应用已重新启动，请重新配对。", 0);
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out); out.putBoolean("inboxOpen", inboxOpen);
    }
    @Override public void onBackPressed() {
        if (inboxOpen) openPage(false); else super.onBackPressed();
    }
    private ScrollView scrollPage(FrameLayout pages) {
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setClipToPadding(false);
        pages.addView(scroll, new FrameLayout.LayoutParams(-1, -1)); return scroll;
    }
    private LinearLayout pageContent(ScrollView scroll) {
        LinearLayout content = stack(); content.setPadding(dp(16), dp(2), dp(16), dp(12));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2)); return content;
    }
    private void openPage(boolean inbox) {
        if (inbox && invitation.hasFocus()) {
            android.view.inputmethod.InputMethodManager keyboard = (android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(invitation.getWindowToken(), 0);
            invitation.clearFocus();
        }
        inboxOpen = inbox;
        transferPage.setVisibility(inbox ? View.GONE : View.VISIBLE); inboxPage.setVisibility(inbox ? View.VISIBLE : View.GONE);
        selectTab(transferTab, !inbox); selectTab(inboxTab, inbox);
        if (inbox && viewInbox.getVisibility() == View.VISIBLE) show("", 0);
    }
    private void selectTab(Button tab, boolean selected) {
        tab.setSelected(selected); tab.setTextColor(selected ? ACCENT : MUTED);
        tab.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
        StateListDrawable fill = new StateListDrawable();
        fill.addState(new int[]{android.R.attr.state_focused}, rounded(SELECTED, 9, ACCENT));
        fill.addState(new int[]{}, rounded(selected ? Color.WHITE : Color.TRANSPARENT, 9, 0));
        tab.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20000000), fill, rounded(Color.WHITE, 9, 0)));
    }
    private LinearLayout row() { LinearLayout out = new LinearLayout(this); out.setGravity(Gravity.CENTER_VERTICAL); return out; }
    private LinearLayout stack() { LinearLayout out = new LinearLayout(this); out.setOrientation(LinearLayout.VERTICAL); return out; }
    private void brand(LinearLayout page) {
        LinearLayout head = row(); head.setPadding(dp(16), dp(10), dp(16), dp(10));
        page.addView(head, new LinearLayout.LayoutParams(-1, -2));
        ImageView mark = new ImageView(this); mark.setImageResource(getApplicationInfo().icon); mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams markLayout = new LinearLayout.LayoutParams(dp(38), dp(38)); markLayout.setMarginEnd(dp(10)); head.addView(mark, markLayout);
        LinearLayout names = stack(); head.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        TextView title = label("网渡", 22, INK, true); title.setPadding(0, 0, 0, 0); names.addView(title);
        TextView subtitle = label("同一网络，设备间文件互传", 12, MUTED, false); subtitle.setPadding(0, 0, 0, 0); names.addView(subtitle);
        connectionState = label("未连接", 12, MUTED, true);
        connectionState.setCompoundDrawablePadding(dp(5)); connectionState.setPadding(dp(8), dp(4), dp(8), dp(4));
        connectionState.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams stateLayout = new LinearLayout.LayoutParams(-2, -2);
        stateLayout.setMarginStart(dp(6)); head.addView(connectionState, stateLayout);
    }
    private LinearLayout card(LinearLayout parent) {
        LinearLayout out = stack(); out.setPadding(dp(14), dp(10), dp(14), dp(14)); out.setBackground(rounded(Color.WHITE, 14, LINE));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(10); parent.addView(out, params); return out;
    }
    private TextView section(LinearLayout card, String text) {
        TextView title = label(text, 17, INK, true); card.addView(title); return title;
    }
    private TextView label(String text, int sp, int color, boolean bold) {
        TextView view = new TextView(this); view.setText(text); view.setTextColor(color); view.setTextSize(sp); view.setPadding(0, dp(3), 0, dp(3));
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD); return view;
    }
    private GradientDrawable rounded(int fill, int radius, int stroke) {
        GradientDrawable bg = new GradientDrawable(); bg.setColor(fill); bg.setCornerRadius(dp(radius));
        if (stroke != 0) bg.setStroke(dp(1), stroke); return bg;
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this); b.setAllCaps(false); b.setText(text); b.setTextSize(15); b.setMinHeight(dp(48));
        b.setPadding(dp(12), dp(8), dp(12), dp(8)); b.setStateListAnimator(null); b.setTypeface(Typeface.DEFAULT, primary ? Typeface.BOLD : Typeface.NORMAL);
        b.setLetterSpacing(0); b.setBackgroundTintList(null);
        int[] disabled = {-android.R.attr.state_enabled};
        StateListDrawable fills = new StateListDrawable();
        fills.addState(disabled, rounded(PALE, 7, 0));
        fills.addState(new int[]{android.R.attr.state_focused}, primary ? rounded(0xff284b98, 7, 0) : rounded(SELECTED, 7, ACCENT));
        fills.addState(new int[]{}, primary ? rounded(ACCENT, 7, 0) : rounded(Color.WHITE, 7, LINE));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33ffffff : 0x18000000), fills, null));
        b.setTextColor(new ColorStateList(new int[][]{disabled, new int[]{}}, new int[]{DISABLED, primary ? Color.WHITE : INK}));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(8); b.setLayoutParams(params);
        return b;
    }
    private Button fileButton(String name, String detail) {
        Button item = button("", false);
        SpannableString text = new SpannableString(name + "\n" + detail);
        text.setSpan(new StyleSpan(Typeface.BOLD), 0, name.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new RelativeSizeSpan(0.85f), name.length() + 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        item.setText(text); item.setContentDescription(name + "，" + detail);
        item.setMaxLines(3); item.setEllipsize(TextUtils.TruncateAt.END);
        item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return item;
    }
    private void empty(LinearLayout list, String text) {
        TextView view = label(text, 14, MUTED, false); view.setGravity(Gravity.CENTER); view.setPadding(dp(11), dp(10), dp(11), dp(10));
        view.setBackground(rounded(PALE, 8, 0)); LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(8); list.addView(view, layout);
    }
    private int dp(int n) { return (int)(n * getResources().getDisplayMetrics().density + 0.5f); }
    private void update() {
        boolean connected = peer != null, hosting = host != null;
        startHost.setVisibility(!connected && !hosting ? View.VISIBLE : View.GONE); startHost.setEnabled(!busy);
        joinPanel.setVisibility(connected || hosting ? View.GONE : View.VISIBLE);
        shared.setVisibility(connected || hosting ? View.VISIBLE : View.GONE);
        boolean waiting = hosting && !host.paired();
        String pin = waiting && host.discoveryAvailable() ? host.shortCode() : null;
        shortCode.setText(pin == null ? "" : pin); pinTile.setVisibility(pin == null ? View.GONE : View.VISIBLE);
        if (hosting && pin == null) releaseDiscoveryLock();
        qrTile.setVisibility(waiting ? View.VISIBLE : View.GONE);
        if (!waiting) qr.setImageDrawable(null);
        disconnect.setVisibility(connected || hosting ? View.VISIBLE : View.GONE); disconnect.setEnabled(!busy);
        disconnect.setText(hosting ? "关闭连接" : "断开连接");
        scan.setEnabled(!busy); connect.setEnabled(!busy); invitation.setEnabled(!busy);
        upload.setText(hosting ? "添加本机共享文件" : "选择文件发送");
        upload.setVisibility(connected || hosting ? View.VISIBLE : View.GONE);
        upload.setEnabled(!busy);
        refresh.setVisibility(connected ? View.VISIBLE : View.GONE); refresh.setEnabled(!busy);
        boolean linked = connected || (hosting && !waiting);
        connectionState.setText(linked ? "已连接" : waiting ? "待配对" : "未连接");
        connectionState.setTextColor(linked ? ACCENT : MUTED);
        connectionState.setBackground(rounded(linked ? SELECTED : Color.WHITE, 12, 0));
        pairTitle.setText(linked ? "设备连接" : "设备配对");
        GradientDrawable indicator = rounded(linked ? ACCENT : DISABLED, 3, 0);
        indicator.setBounds(0, 0, dp(6), dp(6));
        connectionState.setCompoundDrawablesRelative(indicator, null, null, null);
        sharedTitle.setText(connected ? "对方共享" : hosting ? "本机共享" : "共享文件");
        for (int i = 0; i < fileList.getChildCount(); i++) fileList.getChildAt(i).setEnabled((connected || hosting) && !busy);
        device.setText(connected ? "对方 · " + peer.address() : hosting ?
                waiting ? (pin != null ? "让对方输入下面的 6 位配对码，手机也可扫码。" :
                        "6 位码配对暂不可用，请重新开启连接，或让对方手机扫码。") : "本机 · " + host.address() :
                "请先让两台设备连到同一网络。");
        if (busy || hosting) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void renderList() {
        fileList.removeAllViews();
        List<Peer.Entry> shown = host == null ? entries : host.files();
        if (shown.isEmpty() && (host != null || peer != null)) empty(fileList, host != null ? "添加文件后，对方可刷新列表并下载。" :
                "暂无共享文件。对方添加后，点上方「刷新列表」。");
        for (Peer.Entry entry : shown) {
            Button item = fileButton(entry.name, size(entry.size) + (host == null ? "  ·  下载到接收箱" : "  ·  移除共享"));
            item.setOnClickListener(v -> {
                if (busy) return;
                if (host == null) downloadToInbox(entry);
                else { host.remove(entry.id); renderList(); update(); show("已移除共享，不影响源文件。", 0); }
            });
            fileList.addView(item);
        }
    }
    private void chooseNetwork() {
        if (busy || host != null || peer != null) return;
        busy = true; update();
        executor.execute(() -> {
            try {
                List<Inet4Address> addresses = new ArrayList<>(); List<String> labels = new ArrayList<>();
                Enumeration<NetworkInterface> networks = NetworkInterface.getNetworkInterfaces();
                while (networks != null && networks.hasMoreElements()) {
                    NetworkInterface nic = networks.nextElement(); if (!nic.isUp() || nic.isLoopback()) continue;
                    Enumeration<InetAddress> all = nic.getInetAddresses();
                    while (all.hasMoreElements()) {
                        InetAddress ip = all.nextElement();
                        if (!(ip instanceof Inet4Address) || ip.isLinkLocalAddress() || ip.isLoopbackAddress() || ip.isAnyLocalAddress()) continue;
                        addresses.add((Inet4Address)ip); labels.add(ip.getHostAddress() + " · " + nic.getName());
                    }
                }
                ui(() -> {
                    busy = false; update();
                    if (addresses.isEmpty()) show("未找到局域网地址，请先连 Wi-Fi 或开启热点。", 0);
                    else if (addresses.size() == 1) startHosting(addresses.get(0));
                    else new AlertDialog.Builder(this).setTitle("选择与对方相通的网络")
                            .setItems(labels.toArray(new String[0]), (dialog, index) -> startHosting(addresses.get(index)))
                            .setNegativeButton("取消", null).show();
                });
            } catch (Exception e) { failed(e, "无法读取网络地址"); }
        });
    }
    private void startHosting(Inet4Address address) {
        if (busy || host != null || peer != null) return;
        Object token = new Object(); hostToken = token; busy = true; update(); show("正在开启连接…", 0);
        try {
            WifiManager wifi = (WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi != null) {
                discoveryLock = wifi.createMulticastLock("wangdu-discovery");
                discoveryLock.setReferenceCounted(false); discoveryLock.acquire();
            }
        } catch (RuntimeException ignored) { releaseDiscoveryLock(); }
        executor.execute(() -> {
            Host created = null;
            try {
                AndroidIdentity identity = new AndroidIdentity();
                created = new Host(address, identity.context, identity.certificate, inboxFolder(), new Host.Events() {
                    @Override public void paired() { ui(() -> { if (hostToken == token && host != null) { update(); show("已连接，可以传输文件。", 0); } }); }
                    @Override public void tlsFailed(String reason) { ui(() -> {
                        if (hostToken == token && host != null && !host.paired()) show("对方未能配对［TLS］：" + reason + "。", 0);
                    }); }
                    @Override public void shortCodeDisabled() { ui(() -> { if (hostToken == token && host != null) update(); }); }
                    @Override public void status(String message, int percent) { ui(() -> { if (hostToken == token && host != null) show(message, percent); }); }
                    @Override public void received() { ui(() -> {
                        if (hostToken == token && host != null) { renderInbox(); InboxDocuments.changed(MainActivity.this); }
                    }); }
                    @Override public void fault() { ui(() -> {
                        if (hostToken == token) { stopHost(); done("监听已停止，请检查网络后重试。", 0); }
                    }); }
                });
                Bitmap bitmap = qrBitmap(created.invitation()); Host next = created;
                runOnUiThread(() -> {
                    if (destroyed || hostToken != token) { next.close(); return; }
                    host = next; qr.setImageBitmap(bitmap); renderList(); done("", 0);
                });
            } catch (Exception e) {
                if (created != null) created.close();
                ui(() -> { if (hostToken == token) { hostToken = null; releaseDiscoveryLock(); done("无法开启连接，请检查网络、设备安全设置和可用空间。", 0); } });
            }
        });
    }
    private static Bitmap qrBitmap(String code) throws com.google.zxing.WriterException {
        com.google.zxing.common.BitMatrix qr = new QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 336, 336);
        int[] pixels = new int[qr.getWidth() * qr.getHeight()];
        for (int y = 0; y < qr.getHeight(); y++) for (int x = 0; x < qr.getWidth(); x++)
            pixels[y * qr.getWidth() + x] = qr.get(x, y) ? Color.BLACK : Color.WHITE;
        return Bitmap.createBitmap(pixels, qr.getWidth(), qr.getHeight(), Bitmap.Config.ARGB_8888);
    }
    private void releaseDiscoveryLock() {
        if (discoveryLock != null) {
            if (discoveryLock.isHeld()) discoveryLock.release();
            discoveryLock = null;
        }
    }
    private void stopHost() {
        releaseDiscoveryLock();
        hostToken = null; Host current = host; host = null; if (current != null) current.close();
        qr.setImageDrawable(null); renderList();
    }
    private File inboxFolder() { return InboxDocuments.folder(this); }
    private void openInboxFolder() {
        Uri root = InboxDocuments.rootUri();
        Intent files = new Intent(Intent.ACTION_VIEW).setDataAndType(root, DocumentsContract.Root.MIME_TYPE_ITEM);
        try { startActivity(files); return; }
        catch (ActivityNotFoundException | SecurityException ignored) { }
        Intent browse = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        if (Build.VERSION.SDK_INT >= 26) browse.putExtra(DocumentsContract.EXTRA_INITIAL_URI, root);
        try {
            startActivityForResult(browse, BROWSE_INBOX);
            Toast.makeText(this, "未定位到接收箱时，请从文件位置菜单选择「网渡接收箱」。", Toast.LENGTH_LONG).show();
        } catch (ActivityNotFoundException | SecurityException ignored) {
            Toast.makeText(this, "此手机不支持打开系统文件夹，可在接收箱点文件直接打开。", Toast.LENGTH_LONG).show();
        }
    }
    private void openInboxFile(Uri document) {
        try {
            String type = getContentResolver().getType(document);
            if (type == null || DocumentsContract.Document.MIME_TYPE_DIR.equals(type)) return;
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(document, type)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException | SecurityException ignored) {
            Toast.makeText(this, "无法打开文件，请确认文件仍在接收箱且手机有能打开它的应用。", Toast.LENGTH_LONG).show();
        }
    }
    private void renderInbox() {
        inboxList.removeAllViews(); File[] files = inboxFolder().listFiles(File::isFile);
        if (files == null || files.length == 0) { empty(inboxList, "暂未收到文件。"); return; }
        Arrays.sort(files, (a,b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (File file : files) {
            Button item = fileButton(file.getName(), size(file.length()) + "  ·  查看操作");
            inboxList.addView(item);
            item.setOnClickListener(v -> {
                if (busy) return;
                new AlertDialog.Builder(this).setTitle(file.getName()).setItems(new String[]{"打开文件", "另存文件", "从接收箱删除"}, (dialog,index) -> {
                    if (busy) return;
                    if (index == 0) {
                        try { openInboxFile(InboxDocuments.fileUri(file)); }
                        catch (FileNotFoundException ignored) { show("文件已不在接收箱。", 0); renderInbox(); }
                    } else if (index == 1) {
                        pendingExport = file;
                        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream");
                        intent.putExtra(Intent.EXTRA_TITLE, file.getName()); picker(intent, EXPORT);
                    } else new AlertDialog.Builder(this).setMessage("确定从接收箱删除此文件？")
                            .setNegativeButton("取消", null).setPositiveButton("删除", (confirm,which) -> {
                                Uri document = null;
                                try { document = InboxDocuments.fileUri(file); }
                                catch (FileNotFoundException ignored) { }
                                boolean deleted = file.delete();
                                if (deleted) {
                                    if (document != null) revokeUriPermission(document, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                    InboxDocuments.changed(this);
                                }
                                show(deleted ? "已从接收箱删除。" : "无法删除文件。", 0); renderInbox();
                            }).show();
                }).setNegativeButton("取消", null).show();
            });
        }
    }
    private void show(String text, int percent) {
        viewInbox.setVisibility(View.GONE);
        int shown = Math.max(0, Math.min(100, percent));
        activity.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        progress.setVisibility(shown > 0 ? View.VISIBLE : View.GONE);
        percentage.setVisibility(shown > 0 ? View.VISIBLE : View.GONE);
        progress.setProgress(shown); percentage.setText(shown + "%"); status.setText(text);
    }
    private void ui(Runnable f) { runOnUiThread(() -> { if (!destroyed) f.run(); }); }
    private void transferring(String action, long n, long total) { ui(() -> show(action + " · " + size(n) + " / " + size(total), (int)(n * 100 / Math.max(1, total)))); }
    private static String size(long size) {
        if (size < 1024) return size + " B";
        if (size < 1024L * 1024) return String.format(Locale.SIMPLIFIED_CHINESE, "%.1f KB", size / 1024d);
        if (size < 1024L * 1024 * 1024) return String.format(Locale.SIMPLIFIED_CHINESE, "%.1f MB", size / (1024d * 1024));
        return String.format(Locale.SIMPLIFIED_CHINESE, "%.2f GB", size / (1024d * 1024 * 1024));
    }
    private EditText pairingInput(String hint, int type, int maxLength) {
        EditText input = new EditText(this); input.setSingleLine(true);
        input.setTextColor(INK); input.setTextSize(16); input.setHint(hint); input.setHintTextColor(MUTED);
        input.setInputType(type); input.setSaveEnabled(false);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(maxLength)});
        input.setMinHeight(dp(48)); input.setPadding(dp(12), dp(8), dp(12), dp(8));
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused}, rounded(Color.WHITE, 8, ACCENT));
        background.addState(new int[]{}, rounded(PALE, 8, LINE)); input.setBackground(background);
        if (Build.VERSION.SDK_INT >= 26) input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return input;
    }
    private void joinManually() {
        if (busy || peer != null || host != null) return;
        String code = invitation.getText().toString().trim();
        if (!code.matches("[0-9]{6}")) { invitation.setError("请输入对方显示的 6 位配对码"); invitation.requestFocus(); return; }
        pair(code);
    }
    private void pair(String code) {
        if (busy || peer != null || host != null) return;
        ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(invitation.getWindowToken(), 0);
        busy = true; update(); show("正在配对…", 0);
        executor.execute(() -> {
            try {
                Peer connected = Peer.pair(code);
                runOnUiThread(() -> { if (destroyed) { connected.close(); return; } invitation.setText(""); peer = connected; busy = false; renderList(); update(); refresh(); });
            } catch (Exception e) { failed(e, "连接失败"); }
        });
    }
    private void disconnect() {
        if (busy) return;
        if (host != null) { stopHost(); done("连接已关闭，共享列表已清空，接收箱文件仍保留。", 0); return; }
        if (busy || peer == null) return;
        peer.close(); peer = null; entries = Collections.emptyList(); renderList(); update();
        show("已断开。若要再次连接，请在对方设备上关闭后重新开启连接。", 0);
    }
    private void refresh() {
        Peer current = peer; if (busy || current == null) return;
        busy = true; update(); show("正在读取对方共享列表…", 0);
        executor.execute(() -> {
            try { List<Peer.Entry> files = current.list(); ui(() -> { entries = files; renderList(); done(files.isEmpty() ? "" : "对方共享了 " + files.size() + " 个文件。", 0); }); }
            catch (Exception e) { failed(e, "无法读取共享列表"); }
        });
    }
    private void pick() {
        if (busy || (peer == null && host == null)) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true); picker(intent, PICK);
    }
    private void picker(Intent intent, int request) {
        try { startActivityForResult(intent, request); }
        catch (ActivityNotFoundException e) { show("手机没有可用的系统文件选择器。", 0); }
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == BROWSE_INBOX) {
            Uri selected = result == RESULT_OK && data != null ? data.getData() : null;
            if (selected != null && "content".equals(selected.getScheme()) && InboxDocuments.AUTHORITY.equals(selected.getAuthority())
                    && DocumentsContract.isDocumentUri(this, selected)) openInboxFile(selected);
            return;
        }
        File toExport = pendingExport; if (request == EXPORT) pendingExport = null;
        if (result != RESULT_OK || data == null) return;
        if (request == EXPORT && data.getData() != null) {
            Uri target = data.getData();
            if (toExport != null && !busy) export(toExport, target);
            else executor.execute(() -> removePartial(target));
            return;
        }
        if (request == SCAN) { String code = data.getStringExtra("code"); if (code != null) pair(code); }
        else if (request == PICK) {
            List<Uri> list = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    Uri uri = data.getClipData().getItemAt(i).getUri(); if (uri != null) list.add(uri);
                }
            } else if (data.getData() != null) list.add(data.getData());
            if (!list.isEmpty()) { if (host != null) stageShares(list); else send(list); }
        }
    }
    private static final class Source {
        final String name; final long length;
        Source(String name, long length) { this.name = name; this.length = length; }
    }
    private Source describe(Uri uri) {
        String name = "手机文件-" + UUID.randomUUID().toString().substring(0, 8); long length = -1;
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int n = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (n != -1 && !cursor.isNull(n)) name = cursor.getString(n);
                int s = cursor.getColumnIndex(OpenableColumns.SIZE); if (s != -1 && !cursor.isNull(s)) length = cursor.getLong(s);
            }
        }
        return new Source(name, length);
    }
    private InputStream open(Uri uri) throws IOException {
        InputStream stream = getContentResolver().openInputStream(uri); if (stream == null) throw new IOException("File unavailable"); return stream;
    }
    private String sendOne(Peer current, Uri uri, Source source) throws IOException {
        Peer.Progress callback = (n,t) -> transferring("正在发送 · " + source.name, n, t);
        if (source.length >= 0) {
            try (InputStream in = open(uri)) { return current.upload(source.name, source.length, new BufferedInputStream(in, Peer.BUFFER), callback); }
        }
        ui(() -> show("正在读取 · " + source.name, 0));
        File staged = File.createTempFile("wangdu-", ".part", getCacheDir()); long length = 0;
        try {
            try (InputStream in = open(uri); OutputStream out = new FileOutputStream(staged)) {
                byte[] b = new byte[Peer.BUFFER]; int n;
                while ((n = in.read(b)) >= 0) {
                    if (destroyed) throw new InterruptedIOException();
                    length += n; if (length > Peer.MAX_FILE) throw new Peer.RemoteException("单个文件不能超过 20 GB。"); out.write(b, 0, n);
                }
            }
            try (InputStream in = new BufferedInputStream(new FileInputStream(staged), Peer.BUFFER)) { return current.upload(source.name, length, in, callback); }
        } finally { staged.delete(); }
    }
    private void stageShares(List<Uri> sources) {
        Host current = host; if (current == null || busy) return;
        busy = true; update(); show("正在准备共享文件…", 0);
        executor.execute(() -> {
            int count = 0;
            try {
                for (Uri uri : sources) {
                    if (current.files().size() >= Host.MAX_SHARED) throw new Peer.RemoteException("共享列表最多添加 200 个文件。");
                    Source source = describe(uri); InboxStorage.safeName(source.name);
                    if (source.length > Peer.MAX_FILE) throw new Peer.RemoteException("单个文件不能超过 20 GB。");
                    File staged = File.createTempFile("wangdu-share-", ".part", getCacheDir());
                    try {
                        ui(() -> show("正在准备 · " + source.name, 0));
                        try (InputStream in = open(uri); OutputStream out = new BufferedOutputStream(new FileOutputStream(staged))) {
                            byte[] buffer = new byte[Peer.BUFFER]; long length = 0; int n;
                            while ((n = in.read(buffer)) != -1) {
                                if (destroyed || n == 0) throw new InterruptedIOException();
                                length += n; if (length > Peer.MAX_FILE) throw new Peer.RemoteException("单个文件不能超过 20 GB。");
                                out.write(buffer, 0, n);
                            }
                        }
                        current.add(source.name, staged); staged = null; count++;
                    } finally { if (staged != null) staged.delete(); }
                }
                final int shared = count; ui(() -> { renderList(); done("已添加 " + shared + " 个文件。" + (current.paired() ? "请在对方设备上刷新列表。" : "对方加入后即可查看。"), 0); });
            } catch (Exception e) {
                ui(this::renderList); failed(e, count == 0 ? "无法添加共享文件" : "已添加 " + count + " 个，其余未完成");
            }
        });
    }
    private void export(File file, Uri target) {
        busy = true; update(); show("正在另存 · " + file.getName(), 0);
        executor.execute(() -> {
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                try (OutputStream out = getContentResolver().openOutputStream(target, "w")) {
                    if (out == null) throw new IOException("Destination unavailable");
                    Peer.copy(in, out, file.length(), (n,t) -> transferring("正在另存 · " + file.getName(), n,t), false);
                }
                ui(() -> done("已另存 · " + file.getName(), 100));
            } catch (Exception e) {
                failed(e, removePartial(target) ? "另存失败" : "另存失败，请检查保存位置的残留文件");
            }
        });
    }
    private void send(List<Uri> list) {
        Peer current = peer; if (busy || current == null) return;
        busy = true; update(); show("正在准备文件…", 0);
        executor.execute(() -> {
            int count = 0; String last = null;
            try {
                for (Uri uri : list) {
                    Source source = describe(uri); ui(() -> show("正在发送 · " + source.name, 0));
                    last = sendOne(current, uri, source); count++;
                }
                final String message = count == 1 ? "已发送 · " + last : "已发送 " + count + " 个文件。";
                ui(() -> done(message, 100));
            } catch (Exception e) { failed(e, count == 0 ? "发送失败" : "已发送 " + count + " 个文件，其余未完成"); }
        });
    }
    private void downloadToInbox(Peer.Entry entry) {
        Peer current = peer;
        if (busy || current == null) return;
        busy = true; update(); show("正在下载到接收箱 · " + entry.name, 0);
        File inbox = inboxFolder();
        executor.execute(() -> {
            try {
                String saved = InboxStorage.download(current, entry, inbox, (n,t) -> transferring("正在下载到接收箱 · " + entry.name, n, t));
                InboxDocuments.changed(this);
                ui(() -> {
                    renderInbox();
                    if (inboxOpen) done("", 0);
                    else {
                        done("已保存到接收箱 · " + saved, 100);
                        viewInbox.setVisibility(View.VISIBLE);
                    }
                });
            } catch (Exception e) { failed(e, "下载失败"); }
        });
    }
    private boolean removePartial(Uri target) {
        try { return DocumentsContract.deleteDocument(getContentResolver(), target); } catch (Exception ignored) { return false; }
    }
    private void done(String message, int percent) { busy = false; update(); show(message, percent); }
    private void failed(Exception e, String action) {
        String message;
        if (e instanceof Peer.RemoteException) message = e.getMessage();
        else if (e instanceof SSLException || e instanceof GeneralSecurityException) message = "无法验证对方设备，请使用当前配对码重新配对。";
        else if (e instanceof SocketTimeoutException) message = "连接超时。请检查是否在同一网络、网卡是否选对，以及防火墙设置。";
        else if (e instanceof java.net.ConnectException || e instanceof java.net.NoRouteToHostException) message = "无法连接对方设备。请确认对方仍开启连接，并检查网络及防火墙。";
        else if (e instanceof SecurityException) message = "无法访问所选文件或保存位置。";
        else message = "请检查连接、文件权限和可用空间后重试。";
        ui(() -> done(action + "：" + message, 0));
    }
    @Override public void onDestroy() {
        destroyed = true; releaseDiscoveryLock(); if (host != null) host.close(); Peer current = peer; if (current != null) current.close(); executor.shutdown(); super.onDestroy();
    }
}
