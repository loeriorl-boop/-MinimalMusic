package com.minimalmusic.tv;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;
import android.widget.*;
import org.json.JSONObject;
import java.net.*;
import java.io.*;
import java.util.concurrent.*;
import android.util.Base64;

public class MainActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private LinearLayout root, right;
    private FrameLayout left, coverFrame;
    private ImageView cover, qr;
    private TextView status, title, artist;
    private EditText serverInput;
    private String qrKey = "";
    private ScheduledExecutorService poller;
    private int panelColor = 0xff596477;

    int dp(float v) { return (int)(v * getResources().getDisplayMetrics().density); }
    GradientDrawable bg(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radius)); return d;
    }
    TextView label(String s, int size, int color) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color); return t;
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().getDecorView().setSystemUiVisibility(5894 | 1024 | 512);
        build();
    }
    void build() {
        root = new LinearLayout(this); root.setOrientation(LinearLayout.HORIZONTAL); root.setBackgroundColor(0xfff5f0e7); setContentView(root);
        left = new FrameLayout(this); left.setBackgroundColor(panelColor);
        root.addView(left, new LinearLayout.LayoutParams(0,-1,35));
        coverFrame = new FrameLayout(this);
        coverFrame.setBackground(bg(0xffc58b70,20));
        FrameLayout.LayoutParams cfp = new FrameLayout.LayoutParams(dp(240),dp(240),Gravity.CENTER);
        left.addView(coverFrame,cfp);
        cover = new ImageView(this); cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setImageBitmap(sampleCover()); coverFrame.addView(cover,new FrameLayout.LayoutParams(-1,-1));
        extractColor(sampleCover());

        right = new LinearLayout(this); right.setOrientation(LinearLayout.VERTICAL); right.setGravity(Gravity.CENTER_VERTICAL); right.setPadding(dp(36),dp(20),dp(28),dp(20));
        root.addView(right,new LinearLayout.LayoutParams(0,-1,65));
        TextView now=label("NOW PLAYING",12,0xffc78354); now.setLetterSpacing(.16f); right.addView(now);
        title=label("等待登录",32,0xff20334b); title.setTypeface(Typeface.SERIF,Typeface.BOLD);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(18); right.addView(title,p);
        artist=label("网易云音乐",15,0xff888783); p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(8); right.addView(artist,p);

        TextView login=label("扫码登录",18,0xff20334b); p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(28); right.addView(login,p);
        serverInput=new EditText(this); serverInput.setSingleLine(true); serverInput.setTextSize(13); serverInput.setHint("输入已部署的网易云 API 地址，例如 https://你的域名");
        right.addView(serverInput,new LinearLayout.LayoutParams(-1,dp(48)));
        qr=new ImageView(this); qr.setScaleType(ImageView.ScaleType.FIT_CENTER); qr.setBackground(bg(0xffffffff,12));
        p=new LinearLayout.LayoutParams(dp(150),dp(150)); p.topMargin=dp(8); right.addView(qr,p);
        status=label("填写 API 地址后生成真实二维码",13,0xffc78354); p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(8); right.addView(status,p);
        Button start=new Button(this); start.setText("获取登录二维码"); p=new LinearLayout.LayoutParams(-2,dp(48)); p.topMargin=dp(8); right.addView(start,p);
        start.setOnClickListener(v -> startLogin());
    }
    Bitmap sampleCover() {
        Bitmap b=Bitmap.createBitmap(400,400,Bitmap.Config.ARGB_8888); Canvas c=new Canvas(b);
        Paint p=new Paint(3); p.setShader(new LinearGradient(0,0,400,400,new int[]{0xffd5a27e,0xff805f67,0xff283e54},null,Shader.TileMode.CLAMP)); c.drawRect(0,0,400,400,p);
        p.setShader(null); p.setColor(0x55ffffff); c.drawCircle(200,200,105,p); return b;
    }
    void extractColor(Bitmap b) {
        long r=0,g=0,bl=0,n=0;
        for(int y=0;y<b.getHeight();y+=8) for(int x=0;x<b.getWidth();x+=8) { int c=b.getPixel(x,y); r+=Color.red(c);g+=Color.green(c);bl+=Color.blue(c);n++; }
        if(n==0)return;
        int target=Color.rgb((int)(r/n),(int)(g/n),(int)(bl/n));
        ValueAnimatorCompat.animate(this,left,panelColor,target);
        panelColor=target;
    }
    void startLogin() {
        String base=serverInput.getText().toString().trim().replaceAll("/+$","");
        if(!base.startsWith("https://")) { status.setText("请填写有效的 HTTPS API 地址"); return; }
        status.setText("正在获取二维码…");
        io.execute(() -> {
            try {
                JSONObject k=get(base+"/login/qr/key?timestamp="+System.currentTimeMillis());
                qrKey=k.getJSONObject("data").getString("unikey");
                JSONObject q=get(base+"/login/qr/create?key="+URLEncoder.encode(qrKey,"UTF-8")+"&qrimg=true");
                String data=q.getJSONObject("data").optString("qrimg","");
                if(data.startsWith("data:image")) data=data.substring(data.indexOf(',')+1);
                byte[] bytes=Base64.decode(data,Base64.DEFAULT);
                Bitmap image=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
                runOnUiThread(() -> { qr.setImageBitmap(image); status.setText("请用网易云音乐 APP 扫码"); });
                if(poller!=null) poller.shutdownNow();
                poller=Executors.newSingleThreadScheduledExecutor();
                poller.scheduleAtFixedRate(() -> check(base),3,3,TimeUnit.SECONDS);
            } catch(Exception e) { runOnUiThread(() -> status.setText("获取二维码失败：检查 API 地址和服务状态")); }
        });
    }
    void check(String base) {
        try {
            JSONObject j=get(base+"/login/qr/check?key="+URLEncoder.encode(qrKey,"UTF-8")+"&timestamp="+System.currentTimeMillis());
            int code=j.optInt("code",0);
            String msg=code==801?"等待扫码…":code==802?"已扫码，请在手机确认":code==803?"登录成功，会话已保存":code==800?"二维码已过期，请重新获取":"连接中…";
            if(code==803) {
                String cookie=j.optString("cookie","");
                if(cookie.length()>0) {
                    getSharedPreferences("netease_session",MODE_PRIVATE)
                        .edit().putString("cookie",cookie).putLong("saved_at",System.currentTimeMillis()).apply();
                } else {
                    msg="扫码成功，但服务端没有返回会话数据";
                }
            }
            runOnUiThread(() -> status.setText(msg));
            if(code==803 || code==800) poller.shutdown();
        } catch(Exception e) { runOnUiThread(() -> status.setText("检查登录状态失败")); }
    }
    JSONObject get(String address) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(10000); c.setRequestMethod("GET");
        try(InputStream in=c.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[4096]; int n; while((n=in.read(buf))!=-1) out.write(buf,0,n);
            return new JSONObject(new String(out.toByteArray(),"UTF-8"));
        } finally { c.disconnect(); }
    }
    @Override protected void onDestroy() { super.onDestroy(); io.shutdownNow(); if(poller!=null)poller.shutdownNow(); }
    static class ValueAnimatorCompat {
        static void animate(Context c, View v, int from, int to) {
            android.animation.ValueAnimator a=android.animation.ValueAnimator.ofObject(new android.animation.ArgbEvaluator(),from,to);
            a.setDuration(600); a.addUpdateListener(x->v.setBackgroundColor((Integer)x.getAnimatedValue())); a.start();
        }
    }
}
