package com.minimalmusic.tv;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import org.json.JSONArray;

public class MainActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private LinearLayout root, right;
    private FrameLayout left, coverFrame;
    private ImageView cover, qr;
    private TextView status, title, artist;
    private EditText serverInput, searchInput;
    private TextView loginHeading;
    private Button startLoginButton;
    private LinearLayout results;
    private ExoPlayer player;
    private String apiBase = "https://minimalmusic-netease-api.onrender.com";
    private TextView playbackState;
    private ProgressBar playbackProgress;
    private final Handler progressHandler = new Handler(Looper.getMainLooper());
    private final Runnable progressUpdater = new Runnable() {
        @Override public void run() {
            if (player != null && player.getDuration() > 0) {
                int value = (int)(1000L * Math.max(0, player.getCurrentPosition()) / player.getDuration());
                playbackProgress.setProgress(Math.min(1000, value));
            } else if (playbackProgress != null) playbackProgress.setProgress(0);
            progressHandler.postDelayed(this, 500);
        }
    };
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

        loginHeading=label("扫码登录",18,0xff20334b); p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(28); right.addView(loginHeading,p);
        serverInput=new EditText(this); serverInput.setSingleLine(true); serverInput.setTextSize(13); serverInput.setHint("输入已部署的网易云 API 地址，例如 https://你的域名");
        right.addView(serverInput,new LinearLayout.LayoutParams(-1,dp(48)));
        qr=new ImageView(this); qr.setScaleType(ImageView.ScaleType.FIT_CENTER); qr.setBackground(bg(0xffffffff,12));
        p=new LinearLayout.LayoutParams(dp(150),dp(150)); p.topMargin=dp(8); right.addView(qr,p);
        status=label("填写 API 地址后生成真实二维码",13,0xffc78354); p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(8); right.addView(status,p);
        startLoginButton=new Button(this); startLoginButton.setText("获取登录二维码"); p=new LinearLayout.LayoutParams(-2,dp(48)); p.topMargin=dp(8); right.addView(startLoginButton,p);
        startLoginButton.setOnClickListener(v -> startLogin());
        Button logout=new Button(this); logout.setText("退出网易云登录"); p=new LinearLayout.LayoutParams(-2,dp(40)); right.addView(logout,p);
        logout.setOnClickListener(v -> {
            getSharedPreferences("netease_session",MODE_PRIVATE).edit().remove("cookie").remove("saved_at").apply();
            status.setText("已清除本机登录会话");
        });

        searchInput=new EditText(this); searchInput.setSingleLine(true); searchInput.setTextSize(15);
        searchInput.setHint("搜索网易云歌曲"); p=new LinearLayout.LayoutParams(-1,dp(48)); p.topMargin=dp(18); right.addView(searchInput,p);
        Button search=new Button(this); search.setText("搜索歌曲"); p=new LinearLayout.LayoutParams(-2,dp(44)); right.addView(search,p);
        search.setOnClickListener(v -> searchSongs());
        Button podcasts=new Button(this); podcasts.setText("搜索播客"); p=new LinearLayout.LayoutParams(-2,dp(44)); right.addView(podcasts,p);
        podcasts.setOnClickListener(v -> searchPodcasts());
        playbackState=label("尚未播放",12,0xff888783); p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(8); right.addView(playbackState,p);
        playbackProgress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        playbackProgress.setMax(1000);
        android.graphics.drawable.ClipDrawable orangeTrack = new android.graphics.drawable.ClipDrawable(bg(0xffc78354, 2), Gravity.LEFT, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable track = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{bg(0xffe6ded2, 2), orangeTrack});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        playbackProgress.setProgressDrawable(track);
        playbackProgress.setIndeterminate(false);
        playbackProgress.setPadding(0,0,0,0);
        p=new LinearLayout.LayoutParams(-1,dp(3)); p.topMargin=dp(10); right.addView(playbackProgress,p);
        progressHandler.post(progressUpdater);
        results=new LinearLayout(this); results.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll=new ScrollView(this); scroll.addView(results);
        p=new LinearLayout.LayoutParams(-1,0,1); p.topMargin=dp(6); right.addView(scroll,p);
        Button toggle=new Button(this); toggle.setText("播放 / 暂停"); right.addView(toggle,new LinearLayout.LayoutParams(-2,dp(44)));
        toggle.setOnClickListener(v -> { if(player!=null) { if(player.isPlaying()) player.pause(); else player.play(); } });
        apiBase=serverInput.getText().toString().trim();
        serverInput.setText(getSharedPreferences("netease_session",MODE_PRIVATE).getString("api_base","https://minimalmusic-netease-api.onrender.com"));
        // Automatically request a real login QR as soon as the screen is ready.
        qr.postDelayed(() -> restoreSessionOrLogin(), 500);
    }
    void restoreSessionOrLogin() {
        String cookie=getSharedPreferences("netease_session",MODE_PRIVATE).getString("cookie","");
        if(cookie.isEmpty()) { startLogin(); return; }
        status.setText("正在恢复网易云登录状态…");
        io.execute(() -> {
            try {
                JSONObject account=get(apiBase+"/user/account");
                JSONObject profile=account.optJSONObject("profile");
                String nickname=profile==null?"网易云账号":profile.optString("nickname","网易云账号");
                runOnUiThread(() -> showLoggedIn(nickname));
            } catch(Exception e) { runOnUiThread(() -> startLogin()); }
        });
    }
    void showLoggedIn(String nickname) {
        if(loginHeading!=null) loginHeading.setVisibility(View.GONE);
        if(serverInput!=null) serverInput.setVisibility(View.GONE);
        if(qr!=null) qr.setVisibility(View.GONE);
        if(startLoginButton!=null) startLoginButton.setVisibility(View.GONE);
        title.setText("欢迎回来");
        artist.setText(nickname);
        status.setText("网易云已登录 · 可以搜索歌曲和播客");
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
        apiBase=base;
        getSharedPreferences("netease_session",MODE_PRIVATE).edit().putString("api_base",base).apply();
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
    void searchSongs() {
        String base=serverInput.getText().toString().trim().replaceAll("/+$","");
        String keyword=searchInput.getText().toString().trim();
        if(!base.startsWith("https://") || keyword.isEmpty()) { playbackState.setText("先填写 API 地址和歌曲名称"); return; }
        apiBase=base; playbackState.setText("正在搜索…"); results.removeAllViews();
        io.execute(() -> {
            try {
                JSONObject response=get(base+"/search?keywords="+URLEncoder.encode(keyword,"UTF-8")+"&type=1&limit=20");
                JSONObject result=response.optJSONObject("result");
                JSONArray songs=result==null?new JSONArray():result.optJSONArray("songs");
                runOnUiThread(() -> {
                    results.removeAllViews();
                    if(songs==null || songs.length()==0) { playbackState.setText("没有找到歌曲"); return; }
                    for(int i=0;i<songs.length();i++) {
                        JSONObject song=songs.optJSONObject(i); if(song==null) continue;
                        long id=song.optLong("id"); String name=song.optString("name","未知歌曲");
                        JSONArray ar=song.optJSONArray("artists"); String singer="";
                        if(ar!=null) for(int j=0;j<ar.length();j++) { if(j>0)singer+=" / "; singer+=ar.optJSONObject(j).optString("name",""); }
                        final long songId=id; final String songName=name; final String songArtist=singer;
                        JSONObject album=song.optJSONObject("album");
                        final String art=album==null?"":album.optString("picUrl","");
                        TextView item=label(name+"  ·  "+singer,15,0xff20334b); item.setPadding(dp(4),dp(10),dp(4),dp(10)); item.setFocusable(true);
                        item.setOnClickListener(v -> playSong(songId,songName,songArtist,art)); results.addView(item,new LinearLayout.LayoutParams(-1,-2));
                    }
                    playbackState.setText("找到 "+songs.length()+" 首歌曲，点击曲目播放");
                });
            } catch(Exception e) { runOnUiThread(() -> playbackState.setText("搜索失败：检查 API 服务")); }
        });
    }
    void searchPodcasts() {
        String base=serverInput.getText().toString().trim().replaceAll("/+$","");
        String keyword=searchInput.getText().toString().trim();
        if(!base.startsWith("https://") || keyword.isEmpty()) { playbackState.setText("先填写 API 地址和播客关键词"); return; }
        apiBase=base; playbackState.setText("正在搜索播客…"); results.removeAllViews();
        io.execute(() -> {
            try {
                JSONObject response=get(base+"/search?keywords="+URLEncoder.encode(keyword,"UTF-8")+"&type=1009&limit=20");
                JSONObject result=response.optJSONObject("result");
                JSONArray radios=result==null?new JSONArray():result.optJSONArray("djRadios");
                runOnUiThread(() -> {
                    results.removeAllViews();
                    if(radios==null || radios.length()==0) { playbackState.setText("没有找到播客"); return; }
                    for(int i=0;i<radios.length();i++) {
                        JSONObject radio=radios.optJSONObject(i); if(radio==null) continue;
                        long rid=radio.optLong("id"); String name=radio.optString("name","播客");
                        String dj=radio.optJSONObject("dj")==null?"":radio.optJSONObject("dj").optString("nickname","");
                        String pic=radio.optString("picUrl","");
                        TextView item=label(name+"  ·  "+dj,15,0xff20334b); item.setPadding(dp(4),dp(10),dp(4),dp(10)); item.setFocusable(true);
                        item.setOnClickListener(v -> loadPodcastPrograms(rid,name,pic));
                        results.addView(item,new LinearLayout.LayoutParams(-1,-2));
                    }
                    playbackState.setText("找到 "+radios.length()+" 个播客，点击查看节目");
                });
            } catch(Exception e) { runOnUiThread(() -> playbackState.setText("播客搜索失败：检查 API 服务")); }
        });
    }
    void loadPodcastPrograms(long rid,String radioName,String art) {
        playbackState.setText("正在读取播客节目…"); results.removeAllViews();
        io.execute(() -> {
            try {
                JSONObject response=get(apiBase+"/dj/program?rid="+rid+"&limit=30");
                JSONArray programs=response.optJSONArray("programs");
                runOnUiThread(() -> {
                    results.removeAllViews();
                    if(programs==null || programs.length()==0) { playbackState.setText("该播客暂时没有可用节目"); return; }
                    for(int i=0;i<programs.length();i++) {
                        JSONObject program=programs.optJSONObject(i); if(program==null) continue;
                        JSONObject main=program.optJSONObject("mainSong");
                        long songId=main==null?0:main.optLong("id");
                        String name=program.optString("name","播客节目");
                        long duration=program.optLong("duration");
                        TextView item=label(name+"  ·  "+(duration>0?(duration/60000)+" 分钟":"节目"),14,0xff20334b);
                        item.setPadding(dp(4),dp(9),dp(4),dp(9)); item.setFocusable(true);
                        item.setOnClickListener(v -> {
                            if(songId>0) playSong(songId,name,radioName,art);
                            else playbackState.setText("此节目没有可用的标准音频资源");
                        });
                        results.addView(item,new LinearLayout.LayoutParams(-1,-2));
                    }
                    playbackState.setText("播客："+radioName+" · 选择节目播放");
                });
            } catch(Exception e) { runOnUiThread(() -> playbackState.setText("读取播客节目失败")); }
        });
    }
    void playSong(long id,String name,String singer,String artUrl) {
        if(id<=0) return; playbackState.setText("正在获取播放地址…");
        io.execute(() -> {
            try {
                JSONObject response=get(apiBase+"/song/url/v1?id="+id+"&level=standard");
                JSONArray data=response.optJSONArray("data");
                String url=data==null||data.length()==0?"":data.optJSONObject(0).optString("url","");
                if(url.isEmpty()) { runOnUiThread(() -> playbackState.setText("歌曲暂不可播放（版权或接口限制）")); return; }
                runOnUiThread(() -> {
                    try {
                        if(player==null) player=new ExoPlayer.Builder(this).build();
                        player.setMediaItem(MediaItem.fromUri(url)); player.prepare(); player.play();
                        playbackProgress.setProgress(0);
                        title.setText(name); artist.setText(singer); playbackState.setText("正在播放 · "+name);
                        if(artUrl!=null && artUrl.startsWith("http")) loadArtwork(artUrl);
                    } catch(Exception e) { playbackState.setText("播放器初始化失败"); }
                });
            } catch(Exception e) { runOnUiThread(() -> playbackState.setText("获取播放地址失败")); }
        });
    }
    void loadArtwork(String address) {
        io.execute(() -> {
            try {
                HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
                c.setConnectTimeout(10000); c.setReadTimeout(10000);
                Bitmap b;
                try(InputStream in=c.getInputStream()) { b=BitmapFactory.decodeStream(in); }
                finally { c.disconnect(); }
                if(b!=null) runOnUiThread(() -> { cover.setImageBitmap(b); extractColor(b); });
            } catch(Exception ignored) { }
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
                }
                try {
                    JSONObject account=get(base+"/user/account");
                    JSONObject profile=account.optJSONObject("profile");
                    String nickname=profile==null?"网易云账号":profile.optString("nickname","网易云账号");
                    final String loggedInName=nickname;
                    runOnUiThread(() -> showLoggedIn(loggedInName));
                    msg="登录成功："+nickname+"（会话已保存）";
                } catch(Exception accountError) {
                    runOnUiThread(() -> showLoggedIn("网易云账号"));
                    msg="扫码成功；账号信息暂时无法读取";
                }
            }
            final String displayMsg=msg;
            if(code!=803) runOnUiThread(() -> status.setText(displayMsg));
            if(code==803 || code==800) poller.shutdown();
        } catch(Exception e) { runOnUiThread(() -> status.setText("检查登录状态失败")); }
    }
    JSONObject get(String address) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(10000); c.setRequestMethod("GET");
        String savedCookie=getSharedPreferences("netease_session",MODE_PRIVATE).getString("cookie","");
        if(savedCookie.length()>0) c.setRequestProperty("Cookie",savedCookie);
        try(InputStream in=c.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[4096]; int n; while((n=in.read(buf))!=-1) out.write(buf,0,n);
            String cookie="";
            java.util.List<String> setCookies=c.getHeaderFields().get("Set-Cookie");
            if(setCookies!=null) {
                StringBuilder saved=new StringBuilder();
                for(String part:setCookies) {
                    String pair=part.split(";",2)[0].trim();
                    if(pair.contains("=")) { if(saved.length()>0)saved.append("; "); saved.append(pair); }
                }
                cookie=saved.toString();
                if(cookie.length()>0) getSharedPreferences("netease_session",MODE_PRIVATE).edit().putString("cookie",cookie).putLong("saved_at",System.currentTimeMillis()).apply();
            }
            return new JSONObject(new String(out.toByteArray(),"UTF-8"));
        } finally { c.disconnect(); }
    }
    @Override protected void onDestroy() { progressHandler.removeCallbacks(progressUpdater); super.onDestroy(); io.shutdownNow(); if(poller!=null)poller.shutdownNow(); if(player!=null)player.release(); }
    static class ValueAnimatorCompat {
        static void animate(Context c, View v, int from, int to) {
            android.animation.ValueAnimator a=android.animation.ValueAnimator.ofObject(new android.animation.ArgbEvaluator(),from,to);
            a.setDuration(600); a.addUpdateListener(x->v.setBackgroundColor((Integer)x.getAnimatedValue())); a.start();
        }
    }
}
