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
import android.content.Intent;
import android.net.Uri;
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
    private final ExecutorService io = Executors.newFixedThreadPool(6);
    // Playback requests must never wait behind playlist artwork or metadata work.
    private final ExecutorService playbackIo = Executors.newFixedThreadPool(2);
    private final ExecutorService artworkIo = new ThreadPoolExecutor(2,3,30,TimeUnit.SECONDS,new LinkedBlockingQueue<Runnable>(48),new ThreadPoolExecutor.DiscardOldestPolicy());
    private final android.util.LruCache<String,Bitmap> artworkCache = new android.util.LruCache<String,Bitmap>(8 * 1024) {
        @Override protected int sizeOf(String key,Bitmap value){return Math.max(1,value.getByteCount()/1024);}
    };
    // Thumbnail bitmaps must never enter the full-resolution playback cache.
    private final android.util.LruCache<String,Bitmap> thumbnailCache = new android.util.LruCache<String,Bitmap>(2 * 1024) {
        @Override protected int sizeOf(String key,Bitmap value){return Math.max(1,value.getByteCount()/1024);}
    };
    private volatile int libraryRequestToken = 0;
    private volatile int playlistRequestToken = 0;
    private static class FastListCacheEntry { final JSONObject data; final long savedAt; FastListCacheEntry(JSONObject d){data=d;savedAt=System.currentTimeMillis();} }
    private final java.util.concurrent.ConcurrentHashMap<String,FastListCacheEntry> fastListCache = new java.util.concurrent.ConcurrentHashMap<>();
    private String cacheFileName(String key) {
        try {
            byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(key.getBytes("UTF-8"));
            StringBuilder out=new StringBuilder();
            for(byte b:digest)out.append(String.format(java.util.Locale.ROOT,"%02x",b&0xff));
            return out.toString();
        } catch(Exception e) { return Integer.toHexString(key.hashCode()); }
    }
    private File persistentCacheFile(String folder,String key) {
        File dir=new File(getFilesDir(),folder);
        if(!dir.exists())dir.mkdirs();
        return new File(dir,cacheFileName(key));
    }
    private JSONObject getFastListResponse(String key) {
        FastListCacheEntry e=fastListCache.get(key);
        if(e!=null && System.currentTimeMillis()-e.savedAt<900000L)return e.data;
        File file=persistentCacheFile("list_cache",key);
        if(!file.isFile())return null;
        try {
            if(System.currentTimeMillis()-file.lastModified()>900000L){file.delete();return null;}
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(FileInputStream in=new FileInputStream(file)){byte[] buffer=new byte[4096];int count;while((count=in.read(buffer))!=-1)bytes.write(buffer,0,count);}
            JSONObject data=new JSONObject(new String(bytes.toByteArray(),"UTF-8"));
            fastListCache.put(key,new FastListCacheEntry(data));
            return data;
        } catch(Exception ignored){return null;}
    }
    private Bitmap loadPersistentArtwork(String key,int sampleSize) {
        File file=persistentCacheFile("artwork_hd_cache_v3",key);
        if(!file.isFile())return null;
        try { BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=sampleSize;return BitmapFactory.decodeFile(file.getAbsolutePath(),options); }
        catch(Exception ignored){return null;}
    }
    private void savePersistentArtwork(String key,Bitmap bitmap) {
        if(bitmap==null)return;
        File file=persistentCacheFile("artwork_hd_cache_v3",key);
        try(FileOutputStream out=new FileOutputStream(file)){bitmap.compress(Bitmap.CompressFormat.PNG,100,out);out.flush();}catch(Exception ignored){}
    }
    private Bitmap loadPersistentPodcastArtwork(String key) {
        File file=persistentCacheFile("podcast_artwork_hd_v1",key);
        if(!file.isFile())return null;
        try { BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=1;return BitmapFactory.decodeFile(file.getAbsolutePath(),options); }
        catch(Exception ignored){return null;}
    }
    private void savePersistentPodcastArtwork(String key,Bitmap bitmap) {
        if(bitmap==null)return;
        File file=persistentCacheFile("podcast_artwork_hd_v1",key);
        try(FileOutputStream out=new FileOutputStream(file)){bitmap.compress(Bitmap.CompressFormat.PNG,100,out);out.flush();}catch(Exception ignored){}
    }
    private String highResolutionArtworkUrl(String address) {
        try {
            URL url=new URL(address);
            if(!url.getHost().toLowerCase(java.util.Locale.ROOT).endsWith("music.126.net"))return address;
            String query=url.getQuery();StringBuilder clean=new StringBuilder();
            if(query!=null)for(String part:query.split("&"))if(!part.startsWith("param=")){if(clean.length()>0)clean.append("&");clean.append(part);}
            if(clean.length()>0)clean.append("&");clean.append("param=1200y1200");
            return new URL(url.getProtocol(),url.getHost(),url.getPort(),url.getPath()+"?"+clean.toString()).toString();
        } catch(Exception ignored){return address;}
    }
    private void animatePageTransition(View target) {
        if(target==null || target.getVisibility()!=View.VISIBLE)return;
        target.animate().cancel();
        target.setAlpha(0.72f);target.setTranslationY(dp(9));
        target.animate().alpha(1f).translationY(0f).setDuration(220L).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }
    private Bitmap loadPersistentThumbnail(String key) {
        File file=persistentCacheFile("artwork_thumbnail_cache",key);
        if(!file.isFile())return null;
        try { BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=4;return BitmapFactory.decodeFile(file.getAbsolutePath(),options); }
        catch(Exception ignored){return null;}
    }
    private void savePersistentThumbnail(String key,Bitmap bitmap) {
        if(bitmap==null)return;
        File file=persistentCacheFile("artwork_thumbnail_cache",key);
        try(FileOutputStream out=new FileOutputStream(file)){bitmap.compress(Bitmap.CompressFormat.JPEG,88,out);out.flush();}catch(Exception ignored){}
    }
    private void saveFastListResponse(String key,JSONObject data) {
        if(data==null)return;
        fastListCache.put(key,new FastListCacheEntry(data));
        File file=persistentCacheFile("list_cache",key);
        File temp=new File(file.getParentFile(),file.getName()+".tmp");
        try(FileOutputStream out=new FileOutputStream(temp)){
            out.write(data.toString().getBytes("UTF-8"));out.flush();
            if(!temp.renameTo(file)){try(FileInputStream in=new FileInputStream(temp);FileOutputStream dest=new FileOutputStream(file)){byte[] buf=new byte[4096];int n;while((n=in.read(buf))>0)dest.write(buf,0,n);}temp.delete();}
        } catch(Exception ignored){temp.delete();}
    }
    private ScrollView libraryScroll;
    private FrameLayout libraryContentFrame, playlistLoadingOverlay;
    private LinearLayout root, right, playbackControls, playbackTransport;
    private View playbackSpacer, playbackTopSpacer, playbackBottomSpacer, playbackMetadataSpacer;
    private FrameLayout left, coverFrame, queuePanel;
    private android.graphics.drawable.Drawable homeLeftBackground, homeRightBackground;
    private boolean heartModeEnabled = false;
    private boolean similarRoamEnabled = false;
    private boolean favoriteRequestPending = false;
    private boolean currentSongFavorited = false;
    private boolean queueMetadataLoading = false;
    private volatile int playbackRequestToken = 0;
    private volatile int modeRequestToken = 0;
    private volatile int artworkRequestToken = 0;
    private boolean currentIsPodcast = false;
    private long currentPodcastRadioId = 0;
    private long currentPodcastProgramId = 0;
    private boolean podcastQueueActive = false;
    private final java.util.ArrayList<Long> queuePodcastProgramIds = new java.util.ArrayList<>();
    private String currentPodcastName = "", currentPodcastHost = "";
    private boolean podcastSearchMode = false;
    private TextView similarRoamView, roamStatusView, modeCaptionView;
    private TextView playlistsTabView, podcastsTabView;
    private boolean podcastTabSelected = false;
    private final java.util.ArrayList<Long> roamSavedIds = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> roamSavedNames = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> roamSavedArtists = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> roamSavedArts = new java.util.ArrayList<>();
    private int roamSavedIndex = -1;
    private long roamSavedSongId = -1;
    private final java.util.ArrayList<Long> likedSongOrder = new java.util.ArrayList<>();
    private ImageView cover, qr;
    private TextView status, title, artist, albumInfo, playlistHeading, playbackNow, homeHeading, repeatTrackView, heartTrackView;
    private String currentLibraryLabel="我的歌单", currentLibraryEndpoint="/user/playlist", currentPlaylistName="";
    private long currentPlaybackPlaylistId=0;
    private long currentPlaylistId=0;
    private EditText serverInput, searchInput;
    private TextView loginHeading;
    private Button startLoginButton;
    private LinearLayout results;
    private ExoPlayer player;
    private String apiBase = "https://minimalmusic-netease-api.onrender.com";
    private long accountUid = 0;
    private final java.util.ArrayList<Long> queueIds = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> queueNames = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> queueArtists = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> queueArts = new java.util.ArrayList<>();
    private int queueIndex = -1;
    private long currentSongId = -1;
    private final java.util.ArrayList<Runnable> embeddedBackStack = new java.util.ArrayList<>();
    private int repeatMode = Player.REPEAT_MODE_ALL;
    private int playbackModeIndex = 1; // 0 顺序，1 列表循环，2 单曲循环，3 随机，4 心动，5 相似漫游
    private boolean shuffleEnabled = false;
    private final java.util.HashSet<Long> shufflePlayedIds = new java.util.HashSet<>();
    private long currentArtistId=0, currentAlbumId=0;
    private TextView playbackState, playPauseView;
    private SeekBar playbackProgress;
    private TextView playbackElapsed, playbackDuration, playbackStereo;
    private boolean userSeekingPlayback = false;
    private final Handler progressHandler = new Handler(Looper.getMainLooper());
    private final Runnable progressUpdater = new Runnable() {
        @Override public void run() {
            if (playbackProgress != null) {
                boolean valid = player != null && player.getDuration() > 0 && !player.isCurrentMediaItemLive();
                long position = valid ? Math.max(0, player.getCurrentPosition()) : 0;
                long duration = valid ? player.getDuration() : 0;
                if (!userSeekingPlayback) playbackProgress.setProgress(valid ? (int)Math.max(0, Math.min(1000, 1000L * position / duration)) : 0);
                if (playbackElapsed != null) playbackElapsed.setText(formatPlaybackTime(position));
                if (playbackDuration != null) playbackDuration.setText(formatPlaybackTime(duration));
            }
            progressHandler.postDelayed(this, 500);
        }
    };
    private String qrKey = "";
    private ScheduledExecutorService poller;
    private ScheduledExecutorService securityPoller;
    private volatile boolean securityVerificationStarted = false;
    private volatile boolean manualLoginMode = false;
    private String pendingPhoneCaptchaPhone = "";
    private String pendingPhoneCaptchaCode = "";
    private boolean pendingPasswordLogin = false;
    private boolean pendingPasswordLoginEmail = false;
    private String pendingPasswordAccount = "";
    private String pendingPasswordSecret = "";
    private int panelColor = 0xff596477;
    private boolean immersivePlayback = false;
    private boolean embeddedContentPage = false;
    private boolean advancingAfterEnded = false;
    private final java.util.ArrayList<Long> lyricTimes = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> lyricLines = new java.util.ArrayList<>();
    private TextView lyricDisplay;
    private final Handler lyricHandler = new Handler(Looper.getMainLooper());
    private final Runnable lyricTicker = new Runnable(){ public void run(){ updateSyncedLyric(); lyricHandler.postDelayed(this,250); }};

    String formatPlaybackTime(long milliseconds) {
        long totalSeconds = Math.max(0, milliseconds) / 1000L;
        return String.format(java.util.Locale.US, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L);
    }

    private void setPlaybackMixedText(TextView view,String value) {
        if(view==null)return;
        String safe=value==null?"":value;
        android.text.SpannableString styled=new android.text.SpannableString(safe);
        android.graphics.Typeface latin;
        try { latin=android.graphics.Typeface.create(android.graphics.Typeface.createFromAsset(getAssets(),"fonts/Inter.ttf"),android.graphics.Typeface.NORMAL); }
        catch(RuntimeException e) { latin=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL); }
        final android.graphics.Typeface latinFaceAll=latin;
        int start=-1;
        for(int i=0;i<safe.length();i++) {
            int cp=safe.codePointAt(i);
            boolean isLatin=Character.UnicodeScript.of(cp)==Character.UnicodeScript.LATIN;
            if(isLatin&&start<0)start=i;
            if(!isLatin&&start>=0) {
                styled.setSpan(new android.text.style.MetricAffectingSpan(){
                    @Override public void updateMeasureState(android.text.TextPaint p){p.setTypeface(latinFaceAll);}
                    @Override public void updateDrawState(android.text.TextPaint p){p.setTypeface(latinFaceAll);}
                },start,i,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                start=-1;
            }
            if(Character.isSupplementaryCodePoint(cp))i++;
        }
        if(start>=0) {
            final android.graphics.Typeface latinFace=latin;
            styled.setSpan(new android.text.style.MetricAffectingSpan(){
                @Override public void updateMeasureState(android.text.TextPaint p){p.setTypeface(latinFace);}
                @Override public void updateDrawState(android.text.TextPaint p){p.setTypeface(latinFace);}
            },start,safe.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        view.setTypeface(android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL));
        view.setText(styled);
    }

    private void fitTitleText(TextView view,float minSp,float maxSp) {
        if(view==null)return;
        view.setSingleLine(true);
        view.setHorizontallyScrolling(false);
        view.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        view.setMarqueeRepeatLimit(-1);
        view.setSelected(true);
        view.post(() -> {
            int available=view.getWidth()-view.getPaddingLeft()-view.getPaddingRight();
            CharSequence value=view.getText();
            if(available<=0||value==null||value.length()==0)return;
            // Always measure from the authored size; never repeatedly shrink an
            // already-shrunk title when Android performs another layout pass.
            android.text.TextPaint paint=new android.text.TextPaint(view.getPaint());
            paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,maxSp,getResources().getDisplayMetrics()));
            float measured=android.text.Layout.getDesiredWidth(value,paint);
            float fitted=maxSp;
            if(measured>available)fitted=Math.max(minSp,maxSp*available/measured);
            view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,fitted);
            view.setHorizontallyScrolling(true);
            view.setSelected(true);
        });
    }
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
        // Wake the hosted API while the login/home UI is being prepared.
        // Render free instances may need a cold start after inactivity.
        warmApiInBackground();
    }

    private void warmApiInBackground() {
        io.execute(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection)new URL(apiBase + "/").openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                connection.setUseCaches(false);
                connection.setRequestProperty("Connection", "close");
                connection.getResponseCode();
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }
    LinearLayout loginPanel, appPanel;
    Button logoutButton;
     private View tvLoginFirstFocus, tvHomeFirstFocus;
    void applyTvFocus(View v, boolean button) {
        v.setFocusable(true);
        v.setFocusableInTouchMode(false);
        v.setClickable(true);
        v.setOnFocusChangeListener((view, focused) -> {
            if (focused) {
                GradientDrawable d=bg(button?0xffffeadb:0xfffff1e7,button?10:6);
                d.setStroke(dp(2),0xffc78354);
                v.setBackground(new android.graphics.drawable.InsetDrawable(d,dp(4),dp(3),dp(4),dp(3)));
                v.setElevation(dp(2));
                if(v instanceof TextView) ((TextView)v).setTextColor(0xff754322);
            } else {
                v.setBackground(button?bg(0xfff1e9df,9):bg(0x00000000,6));
                v.setElevation(0);
                if(v instanceof TextView) ((TextView)v).setTextColor(button?0xffc78354:0xff20334b);
            }
        });
    }
    TextView actionText(String text) {
        TextView v=label(text,13,0xffc78354);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(12),dp(8),dp(12),dp(8));
        v.setBackground(bg(0xfff1e9df,9));
        applyTvFocus(v,true);
        return v;
    }
    void build() {
        root=new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(0xfffbfaf7);
        setContentView(root);

        left=new FrameLayout(this);
        left.setBackgroundColor(panelColor);
        root.addView(left,new LinearLayout.LayoutParams(0,-1,36));
        coverFrame=new FrameLayout(this);
        coverFrame.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        coverFrame.setVisibility(View.GONE);
        FrameLayout.LayoutParams cp=new FrameLayout.LayoutParams(dp(260),dp(260),Gravity.CENTER);
        left.addView(coverFrame,cp);
        cover=new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        cover.setVisibility(View.GONE);
        coverFrame.addView(cover,new FrameLayout.LayoutParams(-1,-1));
        coverFrame.setFocusable(true);coverFrame.setClickable(true);
        coverFrame.setOnClickListener(v->{if(accountUid>0)enterImmersivePlayback();});
        left.setBackgroundColor(0xfffbfaf7);

        right=new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(34),dp(24),dp(30),dp(20));
        right.setBackgroundColor(0xfffbfaf7);
        root.addView(right,new LinearLayout.LayoutParams(0,-1,64));
        TextView settingsEntry=label("⚙  Setting",13,0xffc78354); settingsEntry.setGravity(Gravity.CENTER); settingsEntry.setPadding(dp(10),dp(4),dp(10),dp(4)); settingsEntry.setFocusable(true); settingsEntry.setFocusableInTouchMode(false); settingsEntry.setClickable(true); applyTvFocus(settingsEntry,false); settingsEntry.setOnClickListener(v->showSettings()); LinearLayout.LayoutParams settingsLp=new LinearLayout.LayoutParams(-2,dp(34)); settingsLp.gravity=Gravity.RIGHT; right.addView(settingsEntry,settingsLp);

        playbackTopSpacer=new View(this);playbackTopSpacer.setVisibility(View.VISIBLE);
        right.addView(playbackTopSpacer,new LinearLayout.LayoutParams(1,0,1));
        playbackNow=label("NOW PLAYING",15,0xffc78354);
        playbackNow.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        playbackNow.setLetterSpacing(.18f);
        right.addView(playbackNow);
        playbackMetadataSpacer=new View(this);
        right.addView(playbackMetadataSpacer,new LinearLayout.LayoutParams(1,0,1));
        title=label("等待登录",30,0xff142d46);
        Typeface displaySerif;
        try {
            displaySerif=Typeface.createFromAsset(getAssets(),"fonts/Inter.ttf");
        } catch (RuntimeException fontError) {
            displaySerif=Typeface.create("serif",Typeface.NORMAL);
        }
        title.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));
        title.setSingleLine(true);title.setMaxLines(1);title.setEllipsize(android.text.TextUtils.TruncateAt.END);title.setHorizontallyScrolling(true);
        title.setIncludeFontPadding(false);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setLetterSpacing(-.02f);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.topMargin=dp(8); right.addView(title,p);
        artist=label("MinimalMusic",15,0xffc78354);
        artist.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));
        artist.setTextColor(0xffc78354);
        artist.setIncludeFontPadding(false);
        p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(2);right.addView(artist,p);
        albumInfo=label("",16,0xff898781);
        albumInfo.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));
        albumInfo.setIncludeFontPadding(false);
        albumInfo.setLetterSpacing(0f);
        p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(2);right.addView(albumInfo,p);
        artist.setFocusable(true); artist.setClickable(true);
        albumInfo.setFocusable(true); albumInfo.setClickable(true);
        artist.setOnClickListener(v->openCurrentArtist());
        albumInfo.setOnClickListener(v->openCurrentAlbumPage());
        playbackState=label("尚未播放",12,0xff898781);
        p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(12);right.addView(playbackState,p);
        playbackBottomSpacer=new View(this);playbackBottomSpacer.setVisibility(View.VISIBLE);
        right.addView(playbackBottomSpacer,new LinearLayout.LayoutParams(1,0,1));
        playbackProgress=new SeekBar(this);
        playbackProgress.setMax(1000);
        android.graphics.drawable.ClipDrawable orangeTrack=new android.graphics.drawable.ClipDrawable(bg(0xffc78354,2),Gravity.LEFT,android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable track=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{bg(0xffe6ded2,2),orangeTrack});
        track.setId(0,android.R.id.background);track.setId(1,android.R.id.progress);
        playbackProgress.setProgressDrawable(track);
        playbackProgress.setThumb(bg(0xffc78354,8));
        playbackProgress.setIndeterminate(false);playbackProgress.setPadding(0,0,0,0);
        playbackProgress.setFocusable(true);playbackProgress.setFocusableInTouchMode(false);
        playbackProgress.setContentDescription("播放进度，使用左右键调整；每次移动约五秒");
        playbackProgress.setOnKeyListener((v,keyCode,event)->{
            if(keyCode!=KeyEvent.KEYCODE_DPAD_LEFT&&keyCode!=KeyEvent.KEYCODE_DPAD_RIGHT)return false;
            if(event.getAction()==KeyEvent.ACTION_DOWN){
                if(player==null||player.getDuration()<=0||player.isCurrentMediaItemLive())return true;
                if(event.getRepeatCount()==0||event.getRepeatCount()%3==0){
                    long step=5000L;
                    long target=player.getCurrentPosition()+(keyCode==KeyEvent.KEYCODE_DPAD_RIGHT?step:-step);
                    player.seekTo(Math.max(0,Math.min(player.getDuration(),target)));
                    userSeekingPlayback=true;
                }
                return true;
            }
            if(event.getAction()==KeyEvent.ACTION_UP){userSeekingPlayback=false;return true;}
            return true;
        });
        playbackProgress.setOnFocusChangeListener((v,focused)->{
            v.setBackground(focused?bg(0xfffff1e7,4):null);
            v.setElevation(focused?dp(2):0);
        });
        playbackProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onStartTrackingTouch(SeekBar bar){userSeekingPlayback=true;}
            @Override public void onProgressChanged(SeekBar bar,int progress,boolean fromUser){
                if(fromUser && player!=null && player.getDuration()>0 && !player.isCurrentMediaItemLive()){
                    player.seekTo(player.getDuration()*progress/1000L);
                }
            }
            @Override public void onStopTrackingTouch(SeekBar bar){userSeekingPlayback=false;}
        });
        progressHandler.post(progressUpdater);

        loginPanel=new LinearLayout(this);
        loginPanel.setOrientation(LinearLayout.VERTICAL);
        p=new LinearLayout.LayoutParams(-1,0,1);p.topMargin=dp(18);right.addView(loginPanel,p);
        loginHeading=label("登录网易云音乐",19,0xff344052);
        loginHeading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);loginPanel.addView(loginHeading);
        TextView loginHint=label("使用网易云网页登录，或导入已有登录凭证",12,0xff898781);
        p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(7);loginPanel.addView(loginHint,p);
        TextView qrLogin=actionText("扫码登录网易云音乐");
         tvLoginFirstFocus=qrLogin;
        p=new LinearLayout.LayoutParams(-1,dp(46));p.topMargin=dp(18);loginPanel.addView(qrLogin,p);
        qrLogin.setOnClickListener(v->startQrLogin());
        TextView webLogin=actionText("打开网易云网页登录");
        p=new LinearLayout.LayoutParams(-1,dp(42));p.topMargin=dp(8);loginPanel.addView(webLogin,p);
        webLogin.setOnClickListener(v->{manualLoginMode=true;stopQrPollingForManualLogin();showNeteaseWebLogin();});
        TextView accountLogin=actionText("账号 / 密码登录");
        p=new LinearLayout.LayoutParams(-1,dp(42));p.topMargin=dp(8);loginPanel.addView(accountLogin,p);
        accountLogin.setOnClickListener(v->{manualLoginMode=true;stopQrPollingForManualLogin();showPasswordLogin(true);});
        TextView phoneCaptchaLogin=actionText("手机号验证码登录");
        p=new LinearLayout.LayoutParams(-1,dp(42));p.topMargin=dp(8);loginPanel.addView(phoneCaptchaLogin,p);
        phoneCaptchaLogin.setOnClickListener(v->{manualLoginMode=true;stopQrPollingForManualLogin();showPasswordLogin(false);});
        TextView importCookie=actionText("导入已有账号 Cookie");
        p=new LinearLayout.LayoutParams(-1,dp(36));p.topMargin=dp(7);loginPanel.addView(importCookie,p);
        importCookie.setOnClickListener(v->{manualLoginMode=true;stopQrPollingForManualLogin();showCookieImportDialog();});
        status=label("可使用网易云 APP 扫码登录，也可选择网页登录或导入 Cookie。",12,0xffc78354);
        p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(14);loginPanel.addView(status,p);
        serverInput=new EditText(this);serverInput.setSingleLine(true);serverInput.setTextSize(12);
        serverInput.setHint("网易云 API 地址");
        serverInput.setShowSoftInputOnFocus(false);
        serverInput.setVisibility(View.GONE);
        p=new LinearLayout.LayoutParams(-1,dp(1));loginPanel.addView(serverInput,p);
        qr=new ImageView(this);qr.setVisibility(View.GONE);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);qr.setAdjustViewBounds(true);qr.setBackground(bg(0xffffffff,8));qr.setPadding(dp(8),dp(8),dp(8),dp(8));
        p=new LinearLayout.LayoutParams(dp(190),dp(190));loginPanel.addView(qr,p);

        appPanel=new LinearLayout(this);
        appPanel.setOrientation(LinearLayout.VERTICAL);
        appPanel.setVisibility(View.GONE);
        p=new LinearLayout.LayoutParams(-1,0,1);p.topMargin=dp(18);right.addView(appPanel,p);
        playlistHeading=label("音乐",19,0xff344052);
        playlistHeading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        appPanel.addView(playlistHeading);
        LinearLayout homeTabs=new LinearLayout(this);
        homeTabs.setOrientation(LinearLayout.HORIZONTAL);
        homeTabs.setGravity(Gravity.CENTER_VERTICAL);
        p=new LinearLayout.LayoutParams(-1,dp(38));p.topMargin=dp(5);appPanel.addView(homeTabs,p);
        playlistsTabView=label("歌单",14,0xffc78354);
        podcastsTabView=label("播客",14,0xff8e887f);
        for(TextView tab:new TextView[]{playlistsTabView,podcastsTabView}){
            tab.setGravity(Gravity.CENTER);tab.setFocusable(true);tab.setFocusableInTouchMode(false);tab.setClickable(true);
            tab.setBackground(bg(0x00000000,8));
            homeTabs.addView(tab,new LinearLayout.LayoutParams(dp(82),-1));
            tab.setOnFocusChangeListener((v,focused)->v.setBackground(focused?bg(0xffffeadb,8):bg(0x00000000,8)));
        }
        playlistsTabView.setOnClickListener(v->switchHomeTab(false));
        podcastsTabView.setOnClickListener(v->switchHomeTab(true));
        playlistsTabView.setOnKeyListener((v,key,event)->{
            if(event.getAction()==KeyEvent.ACTION_UP&&key==KeyEvent.KEYCODE_DPAD_RIGHT){podcastsTabView.requestFocus();switchHomeTab(true);return true;}
            return false;
        });
        podcastsTabView.setOnKeyListener((v,key,event)->{
            if(event.getAction()==KeyEvent.ACTION_UP&&key==KeyEvent.KEYCODE_DPAD_LEFT){playlistsTabView.requestFocus();switchHomeTab(false);return true;}
            return false;
        });
        searchInput=new EditText(this);searchInput.setSingleLine(true);searchInput.setTextSize(12);
        searchInput.setPadding(dp(6),0,dp(6),0);
        searchInput.setEllipsize(android.text.TextUtils.TruncateAt.END);
        searchInput.setHint("搜索歌曲或歌手");searchInput.setTextSize(12);searchInput.setPadding(dp(5),0,dp(5),0);searchInput.setSingleLine(true);searchInput.setMinWidth(0);
        p=new LinearLayout.LayoutParams(-1,dp(34));p.topMargin=dp(4);appPanel.addView(searchInput,p);
        LinearLayout searchRow=new LinearLayout(this);searchRow.setGravity(Gravity.CENTER_VERTICAL);
        p=new LinearLayout.LayoutParams(-1,dp(32));p.topMargin=dp(3);appPanel.addView(searchRow,p);
        TextView search=actionText("搜索歌曲");search.setTag("tv_first_focus");tvHomeFirstFocus=search;searchRow.addView(search,new LinearLayout.LayoutParams(0,-1,1));
        search.setOnClickListener(v->{if(podcastSearchMode)searchPodcasts();else searchSongs();});
        TextView features=actionText("更多功能");p=new LinearLayout.LayoutParams(0,-1,1);p.leftMargin=dp(8);searchRow.addView(features,p);
        features.setOnClickListener(v->showFeatureMenu());
        ScrollView scroll=new ScrollView(this);
        libraryScroll=scroll;
        scroll.setOnScrollChangeListener((View v,int x,int y,int oldX,int oldY)->loadVisiblePlaylistArtwork());
        scroll.setFocusable(false);
        scroll.setFocusableInTouchMode(false);
        results=new LinearLayout(this);results.setOrientation(LinearLayout.VERTICAL);
        results.setFocusable(false);
        results.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scroll.addView(results);
        libraryContentFrame=new FrameLayout(this);
        libraryContentFrame.setClipToPadding(false);
        libraryContentFrame.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        playlistLoadingOverlay=new FrameLayout(this);
        playlistLoadingOverlay.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        playlistLoadingOverlay.setVisibility(View.GONE);
        ProgressBar playlistSpinner=new ProgressBar(this);
        playlistSpinner.setIndeterminate(true);
        if(android.os.Build.VERSION.SDK_INT>=21) playlistSpinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xffc78354));
        FrameLayout.LayoutParams spinnerLp=new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.CENTER);
        playlistLoadingOverlay.addView(playlistSpinner,spinnerLp);
        libraryContentFrame.addView(playlistLoadingOverlay,new FrameLayout.LayoutParams(-1,-1));
        p=new LinearLayout.LayoutParams(-1,0,1);p.topMargin=dp(3);appPanel.addView(libraryContentFrame,p);

        playbackSpacer=new View(this);
        playbackSpacer.setVisibility(View.GONE);
        right.addView(playbackSpacer,new LinearLayout.LayoutParams(1,0,1));
        playbackControls=new LinearLayout(this);
        playbackControls.setOrientation(LinearLayout.VERTICAL);
        playbackControls.setVisibility(View.VISIBLE);
        right.addView(playbackControls,new LinearLayout.LayoutParams(-1,-2));
        playbackTransport=new LinearLayout(this);
        LinearLayout transport=playbackTransport;
        transport.setGravity(Gravity.CENTER);
        p=new LinearLayout.LayoutParams(-1,dp(32));
        playbackControls.addView(transport,p);
        TextView previousTrack=label("⏮",16,0xffaaa7a0);
        TextView playPause=label("▶",16,0xffaaa7a0);playPauseView=playPause;
        TextView nextTrack=label("⏭",16,0xffaaa7a0);
        repeatTrackView=label("↻",21,0xffaaa7a0); TextView repeatTrack=repeatTrackView;
        heartTrackView=label("",17,0xffaaa7a0);
        heartTrackView.setContentDescription("收藏当前歌曲");setFavoriteIcon(false);
        similarRoamView=label(" ",18,0xffaaa7a0);similarRoamView.setContentDescription("开始相似歌曲漫游");
        similarRoamView.setGravity(Gravity.CENTER);setRoamIcon();
        roamStatusView=label("漫游中",9,0xffc78354);roamStatusView.setVisibility(View.GONE);
        TextView queueTrack=label("",17,0xffaaa7a0);QueueListIconDrawable queueIcon=new QueueListIconDrawable();queueIcon.setBounds(0,0,dp(22),dp(22));queueTrack.setCompoundDrawables(queueIcon,null,null,null);queueTrack.setGravity(Gravity.CENTER);queueTrack.setMinWidth(dp(28));queueTrack.setContentDescription("当前播放列表");
        TextView[] transportItems={previousTrack,playPause,nextTrack,repeatTrack,heartTrackView,similarRoamView,queueTrack};
        for(int ti=0;ti<transportItems.length;ti++){
            TextView control=transportItems[ti];control.setGravity(Gravity.CENTER);control.setIncludeFontPadding(false);
            control.setFocusable(true);control.setClickable(true);
            control.setPadding(dp(8),0,dp(8),0);
            control.setOnFocusChangeListener((v,focused)->{
                ((TextView)v).setTextColor(focused?0xffc78354:0xffaaa7a0);
                v.setBackground(focused?bg(0xffffeadb,6):bg(0x00000000,6));
                v.setElevation(focused?dp(3):0);
            });
            transport.addView(control,new LinearLayout.LayoutParams(0,-1,1));
        }
        LinearLayout modeLabels=new LinearLayout(this);modeLabels.setOrientation(LinearLayout.HORIZONTAL);
        for(int mi=0;mi<7;mi++){TextView caption=label(mi==3?"顺序播放":"",8,0xff99948b);caption.setGravity(Gravity.CENTER);caption.setSingleLine(true);modeLabels.addView(caption,new LinearLayout.LayoutParams(0,dp(11),1));if(mi==3)modeCaptionView=caption;}
        playbackControls.addView(modeLabels,new LinearLayout.LayoutParams(-1,dp(11)));
        LinearLayout roamHint=new LinearLayout(this);roamHint.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);roamHint.addView(roamStatusView);playbackControls.addView(roamHint,new LinearLayout.LayoutParams(-1,dp(9)));
        previousTrack.setOnClickListener(v->playQueueStep(-1));
        playPause.setOnClickListener(v->togglePlayback());
        nextTrack.setOnClickListener(v->playQueueStep(1));
        updatePlaybackModeControl();
        repeatTrack.setOnClickListener(v->cycleRepeat());
        heartTrackView.setOnClickListener(v->toggleFavoriteCurrentSong());
        similarRoamView.setOnClickListener(v->handleSimilarRoamButton());
        queueTrack.setContentDescription("当前播放列表");
        queueTrack.setOnClickListener(v->showQueue());
        playbackStereo=label("STEREO",12,0xff6f7077);
        playbackStereo.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        playbackStereo.setLetterSpacing(.14f);
        playbackStereo.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        p=new LinearLayout.LayoutParams(-1,dp(22));p.bottomMargin=dp(2);playbackControls.addView(playbackStereo,0,p);
        playbackProgress.setFocusable(true);
        p=new LinearLayout.LayoutParams(-1,dp(3));p.bottomMargin=dp(1);playbackControls.addView(playbackProgress,1,p);
        LinearLayout playbackTimes=new LinearLayout(this);
        playbackTimes.setOrientation(LinearLayout.HORIZONTAL);
        playbackTimes.setGravity(Gravity.CENTER_VERTICAL);
        p=new LinearLayout.LayoutParams(-1,dp(25));p.topMargin=dp(3);playbackControls.addView(playbackTimes,2,p);
        playbackElapsed=label("0:00",12,0xff6f7077);
        playbackDuration=label("0:00",12,0xff6f7077);
        playbackTimes.addView(playbackElapsed,new LinearLayout.LayoutParams(0,-2,1));
        playbackDuration.setGravity(Gravity.RIGHT);
        playbackTimes.addView(playbackDuration,new LinearLayout.LayoutParams(0,-2,1));

        serverInput.setText(getSharedPreferences("netease_session",MODE_PRIVATE).getString("api_base","https://minimalmusic-netease-api.onrender.com"));
        apiBase=serverInput.getText().toString().trim();
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        loginPanel.setFocusable(false);
        loginPanel.setFocusableInTouchMode(false);
        loginPanel.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        serverInput.clearFocus();
        qr.postDelayed(()->restoreSessionOrLogin(),500);
    }
    void switchHomeTab(boolean podcasts){
        podcastTabSelected=podcasts;
        if(playlistsTabView!=null)playlistsTabView.setTextColor(podcasts?0xff8e887f:0xffc78354);
        if(podcastsTabView!=null)podcastsTabView.setTextColor(podcasts?0xffc78354:0xff8e887f);
        if(playlistHeading!=null)playlistHeading.setText(podcasts?"播客":"歌单");
        if(podcasts)loadSubscribedPodcasts();
        else loadLibrary("我的歌单","/user/playlist");
    }
    void showFeatureMenu(){
        String[] names={"每日推荐","刷新我的歌单","歌曲评论","心动模式","搜索 MV"};
        new android.app.AlertDialog.Builder(this).setTitle("更多功能").setItems(names,(d,w)->{
            switch(w){
                case 0:loadLibrary("每日推荐","/recommend/songs");break;
                case 1:loadLibrary("我的歌单","/user/playlist");break;
                case 2:showCurrentComments();break;
                case 3:startHeartMode();break;
                case 4:searchMvs();break;
            }
        }).setNegativeButton("关闭",null).show();
    }
    void restoreSessionOrLogin() {
        setLoginLayout(true);
        String cookie=getSharedPreferences("netease_session",MODE_PRIVATE).getString("cookie","");
        if(cookie.isEmpty()) { manualLoginMode=true; qr.setVisibility(View.GONE); status.setText("请选择登录方式：手机号验证码、邮箱密码或扫码登录"); return; }
        status.setText("正在恢复网易云登录状态…");
        io.execute(() -> {
            try {
                JSONObject account=get(apiBase+"/user/account");
                JSONObject profile=account.optJSONObject("profile");
                if(profile==null) throw new IOException("网易云账号接口未返回有效登录资料");
                String nickname=profile.optString("nickname","网易云账号");
                accountUid=profile.optLong("userId",0);
                runOnUiThread(() -> showLoggedIn(nickname));
            } catch(Exception e) {
                // Keep the saved cookie on transient network/API failures. Do not silently
                // discard a recoverable session or immediately force a new QR login.
                runOnUiThread(() -> {
                    setLoginLayout(true);
                    status.setText("暂时无法验证已保存的登录状态，登录信息仍保留。请检查网络/API 地址，或点击“重新获取二维码”重新登录。");
                });
            }
        });
    }
    private boolean focusFirstTvControl(View view) {
        if(view==null||view.getVisibility()!=View.VISIBLE||!view.isEnabled())return false;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)if(focusFirstTvControl(group.getChildAt(i)))return true;
        }
        if(view.isFocusable()&&view.isShown())return view.requestFocus();
        return false;
    }
    void showLoggedIn(String nickname) {
        setLoginLayout(false);
        if(loginPanel!=null) loginPanel.setVisibility(View.GONE);
        if(appPanel!=null) appPanel.setVisibility(View.VISIBLE);
        if(playbackControls!=null) playbackControls.setVisibility(View.VISIBLE);
        if(homeHeading!=null)homeHeading.setText("音乐");
        setPlaybackMixedText(artist,nickname);
        playbackState.setText("已连接网易云音乐");
        loadLibrary("我的歌单","/user/playlist");
        appPanel.post(() -> { if(tvHomeFirstFocus!=null && tvHomeFirstFocus.isShown()) tvHomeFirstFocus.requestFocus(); });
    }
    void setLoginLayout(boolean login) {
        // Login and home screens must not inherit the playback page's weighted spacers.
        if(playbackNow!=null)playbackNow.setVisibility(View.GONE);
        if(title!=null)title.setVisibility(View.GONE);
        if(artist!=null)artist.setVisibility(View.GONE);
        if(albumInfo!=null)albumInfo.setVisibility(View.GONE);
        if(playbackState!=null)playbackState.setVisibility(View.GONE);
        if(playbackProgress!=null)playbackProgress.setVisibility(login?View.GONE:View.VISIBLE);
        if(playbackControls!=null)playbackControls.setVisibility(login?View.GONE:View.VISIBLE);
        if(playbackTopSpacer!=null)playbackTopSpacer.setVisibility(View.GONE);
        if(playbackMetadataSpacer!=null)playbackMetadataSpacer.setVisibility(View.GONE);
        if(playbackBottomSpacer!=null)playbackBottomSpacer.setVisibility(View.GONE);
        if(playbackSpacer!=null)playbackSpacer.setVisibility(View.GONE);
        if(coverFrame!=null)coverFrame.setVisibility(login?View.GONE:View.VISIBLE);
        if(loginPanel!=null)loginPanel.setVisibility(login?View.VISIBLE:View.GONE);
        if(appPanel!=null)appPanel.setVisibility(login?View.GONE:View.VISIBLE);
        if(login && loginPanel!=null) loginPanel.post(() -> { if(tvLoginFirstFocus!=null && tvLoginFirstFocus.isShown()) tvLoginFirstFocus.requestFocus(); });
    }
    void setFavoriteIcon(boolean filled){
        if(heartTrackView==null)return;
        HeartIconDrawable icon=new HeartIconDrawable(filled,filled?0xffe34b55:0xffaaa7a0);
        icon.setBounds(0,0,dp(19),dp(19));heartTrackView.setText("");heartTrackView.setCompoundDrawables(icon,null,null,null);
    }
    final class HeartIconDrawable extends android.graphics.drawable.Drawable {
        private final boolean filled;private final int color;private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        HeartIconDrawable(boolean filled,int color){this.filled=filled;this.color=color;}
        @Override public void draw(Canvas c){
            android.graphics.Rect b=getBounds();float w=b.width(),h=b.height();Path path=new Path();
            path.moveTo(w*.5f,h*.88f);path.cubicTo(w*.42f,h*.80f,w*.08f,h*.52f,w*.08f,h*.30f);
            path.cubicTo(w*.08f,h*.08f,w*.36f,h*.02f,w*.5f,h*.22f);
            path.cubicTo(w*.64f,h*.02f,w*.92f,h*.08f,w*.92f,h*.30f);
            path.cubicTo(w*.92f,h*.52f,w*.58f,h*.80f,w*.5f,h*.88f);path.close();
            p.setColor(color);p.setStyle(filled?Paint.Style.FILL:Paint.Style.STROKE);p.setStrokeWidth(dp(1.7f));p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);c.drawPath(path,p);
        }
        @Override public void setAlpha(int a){} @Override public void setColorFilter(android.graphics.ColorFilter f){} @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
        @Override public int getIntrinsicWidth(){return dp(19);} @Override public int getIntrinsicHeight(){return dp(19);}
    }
    final class QueueListIconDrawable extends android.graphics.drawable.Drawable {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas canvas){
            android.graphics.Rect b=getBounds();float left=b.left+b.width()*.22f,right=b.right-b.width()*.22f;
            paint.setColor(0xffaaa7a0);paint.setStrokeWidth(Math.max(1.7f,dp(2)));paint.setStrokeCap(Paint.Cap.SQUARE);
            for(int i=0;i<3;i++){float y=b.top+b.height()*(.28f+i*.22f);canvas.drawLine(left,y,right,y,paint);}
        }
        @Override public void setAlpha(int alpha){}
        @Override public void setColorFilter(android.graphics.ColorFilter filter){}
        @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
        @Override public int getIntrinsicWidth(){return dp(18);}
        @Override public int getIntrinsicHeight(){return dp(18);}
    }
    void setRoamIcon(){if(similarRoamView==null)return;DiscIconDrawable icon=new DiscIconDrawable();icon.setBounds(0,0,dp(18),dp(18));similarRoamView.setText(" ");similarRoamView.setCompoundDrawables(icon,null,null,null);similarRoamView.setCompoundDrawablePadding(0);}
    final class DiscIconDrawable extends android.graphics.drawable.Drawable {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas canvas){
            android.graphics.Rect b=getBounds();float cx=b.exactCenterX(),cy=b.exactCenterY(),r=Math.min(b.width(),b.height())*.43f;
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeWidth(Math.max(dp(1.8f),r*.14f));paint.setColor(0xffaaa7a0);
            canvas.drawCircle(cx,cy,r,paint);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(Math.max(dp(1.3f),r*.10f));paint.setColor(0xffaaa7a0);canvas.drawCircle(cx,cy,r*.13f,paint);
        }
        @Override public void setAlpha(int alpha){}
        @Override public void setColorFilter(android.graphics.ColorFilter filter){}
        @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
        @Override public int getIntrinsicWidth(){return dp(22);}
        @Override public int getIntrinsicHeight(){return dp(22);}
    }
    Bitmap sampleCover() {
        Bitmap b=Bitmap.createBitmap(400,400,Bitmap.Config.ARGB_8888);
        b.eraseColor(0xffd8d5cf);
        return b;
    }
    void showSettings(){
        String[] items={"播放页皮肤","音源输出设备","账号与登录","缓存与存储","关于"};
        new android.app.AlertDialog.Builder(this).setTitle("MinimalMusic 设置").setItems(items,(d,w)->{
            if(w==0)showSkinSettings();
            else if(w==1)showAudioRoutes();
            else if(w==2)new android.app.AlertDialog.Builder(this).setTitle("账号与登录").setMessage(accountUid>0?"网易云账号已登录，UID："+accountUid:"尚未登录").setPositiveButton("关闭",null).show();
            else if(w==3)new android.app.AlertDialog.Builder(this).setTitle("缓存与存储").setMessage("播放缓存由系统播放器管理；本应用不扫描本地音乐文件。").setPositiveButton("知道了",null).show();
            else new android.app.AlertDialog.Builder(this).setTitle("关于").setMessage("Pure by Logical.\nVersion "+BuildConfig.VERSION_NAME).setPositiveButton("关闭",null).show();
        }).setNegativeButton("关闭",null).show();
    }
    void showSkinSettings(){
        int current=getSharedPreferences("minimal_settings",MODE_PRIVATE).getInt("playback_skin",0);
        new android.app.AlertDialog.Builder(this).setTitle("正在播放页皮肤").setSingleChoiceItems(new String[]{"经典主题","封面氛围渐变","智能配色"},current,(d,w)->{
            getSharedPreferences("minimal_settings",MODE_PRIVATE).edit().putInt("playback_skin",w).apply();
            // The three skins are mutually exclusive; classic and gradient retain their original formulas.
            applyPlaybackSkin(w);
            d.dismiss();
        }).setNegativeButton("关闭",null).show();
    }
    void showAudioRoutes(){
        try{
            android.media.MediaRouter router=(android.media.MediaRouter)getSystemService(Context.MEDIA_ROUTER_SERVICE);
            java.util.ArrayList<android.media.MediaRouter.RouteInfo> routes=new java.util.ArrayList<>();
            java.util.ArrayList<String> labels=new java.util.ArrayList<>();
            for(int i=0;i<router.getRouteCount();i++){android.media.MediaRouter.RouteInfo r=router.getRouteAt(i);if(r.isEnabled()&&(r.getSupportedTypes()&android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO)!=0){routes.add(r);labels.add(r.getName().toString()+"（系统音频路由）");}}
            android.media.AudioManager audio=(android.media.AudioManager)getSystemService(Context.AUDIO_SERVICE);
            if(android.os.Build.VERSION.SDK_INT>=23) {
                for(android.media.AudioDeviceInfo device:audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                    int type=device.getType();
                    if(type==android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type==android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (android.os.Build.VERSION.SDK_INT>=31 && type==android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                        String name=device.getProductName()==null?"蓝牙音频设备":device.getProductName().toString();
                        if(!labels.contains(name+"（蓝牙已连接，系统管理输出）")) labels.add(name+"（蓝牙已连接，系统管理输出）");
                    }
                }
            }
            try {
                android.bluetooth.BluetoothAdapter adapter=android.bluetooth.BluetoothAdapter.getDefaultAdapter();
                if(adapter!=null && adapter.isEnabled()) {
                    java.util.Set<android.bluetooth.BluetoothDevice> paired=adapter.getBondedDevices();
                    if(paired!=null) for(android.bluetooth.BluetoothDevice device:paired) {
                        String name=device.getName();
                        if(name!=null && !name.trim().isEmpty()) {
                            String entry=name+"（已配对，点击打开系统连接）";
                            if(!labels.contains(entry)) labels.add(entry);
                        }
                    }
                }
            } catch(Exception ignored) { }
            if(labels.size()==0){new android.app.AlertDialog.Builder(this).setTitle("音源输出设备").setMessage("目前系统没有报告已连接的蓝牙音频设备。请先在当贝系统设置中配对并连接蓝牙耳机/音箱，再返回此处刷新。").setPositiveButton("蓝牙设置",(d,w)->{try{startActivity(new Intent("android.settings.BLUETOOTH_SETTINGS"));}catch(Exception ignored){try{startActivity(new Intent("android.settings.SETTINGS"));}catch(Exception ignored2){}}}).setNegativeButton("关闭",null).show();return;}
            final java.util.ArrayList<android.media.MediaRouter.RouteInfo> choices=routes;
            new android.app.AlertDialog.Builder(this).setTitle("音源输出设备").setItems(labels.toArray(new String[0]),(d,w)->{
                if(w<choices.size()) router.selectRoute(android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO,choices.get(w));
                else new android.app.AlertDialog.Builder(this).setTitle("蓝牙设备由系统管理").setMessage("Android 7.1 不允许普通应用直接连接或指定某个已配对的 A2DP 设备。请在系统蓝牙设置中连接该设备，连接后音乐会自动切换输出。").setPositiveButton("打开蓝牙设置",(dd,ww)->{try{startActivity(new Intent("android.settings.BLUETOOTH_SETTINGS"));}catch(Exception ignored){try{startActivity(new Intent("android.settings.SETTINGS"));}catch(Exception ignored2){}}}).setNegativeButton("关闭",null).show();
            }).setNegativeButton("刷新", (d,w)->showAudioRoutes()).setNeutralButton("关闭",null).show();
        }catch(Exception e){new android.app.AlertDialog.Builder(this).setTitle("音源输出设备").setMessage("当前系统不支持应用内切换，请使用系统声音设置。").setPositiveButton("关闭",null).show();}
    }
    int lighten(int color,float amount) {
        return Color.rgb((int)(Color.red(color)+(255-Color.red(color))*amount),(int)(Color.green(color)+(255-Color.green(color))*amount),(int)(Color.blue(color)+(255-Color.blue(color))*amount));
    }
    int darken(int color,float amount) {
        return Color.rgb((int)(Color.red(color)*(1f-amount)),(int)(Color.green(color)*(1f-amount)),(int)(Color.blue(color)*(1f-amount)));
    }
    int paletteHue(int color,float shift,float saturationScale,float valueScale){
        float[] hsv=new float[3];Color.colorToHSV(color,hsv);
        hsv[0]=(hsv[0]+shift+360f)%360f;
        hsv[1]=Math.max(0.12f,Math.min(0.62f,hsv[1]*saturationScale));
        hsv[2]=Math.max(0.42f,Math.min(0.98f,hsv[2]*valueScale));
        return Color.HSVToColor(hsv);
    }
    void applySmartPalette(int color) {
        if(!immersivePlayback||right==null||title==null||left==null)return;
        int warm=paletteHue(color,18f,0.72f,1.10f);
        int cool=paletteHue(color,42f,0.58f,0.98f);
        int accent=paletteHue(color,155f,0.62f,1.08f);
        int leftDeep=darken(color,0.24f);
        int rightTop=lighten(warm,0.82f);
        int rightMid=lighten(cool,0.86f);
        int rightBottom=lighten(accent,0.88f);
        left.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{lighten(color,0.32f),leftDeep}));
        right.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{rightTop,rightMid,rightBottom}));
        // Use a deliberately dark, stable foreground on the pale smart-palette surface.
        title.setTextColor(0xff26384b);title.setShadowLayer(0,0,0,0);
        if(artist!=null){artist.setTextColor(0xff8a4b2b);artist.setShadowLayer(0,0,0,0);}
        if(playbackNow!=null){playbackNow.setTextColor(0xff536c61);playbackNow.setShadowLayer(0,0,0,0);}
        if(playbackStereo!=null)playbackStereo.setTextColor(0xff59636c);
        if(playbackElapsed!=null)playbackElapsed.setTextColor(0xff59636c);
        if(playbackDuration!=null)playbackDuration.setTextColor(0xff59636c);
        if(playbackProgress!=null){
            playbackProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
            playbackProgress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x557b817f));
        }
        if(playbackTransport!=null)applySmartTransportColors(playbackTransport,accent);
    }
    void applySmartTransportColors(ViewGroup group,int accent) {
        for(int i=0;i<group.getChildCount();i++){
            View child=group.getChildAt(i);
            if(child instanceof TextView){
                TextView control=(TextView)child;
                boolean selected=control.isFocused();
                // Match classic controls instead of near-black smart-theme icons.
                control.setTextColor(selected?0xffc78354:0xffaaa7a0);
                control.setOnFocusChangeListener((v,focused)->{
                    TextView t=(TextView)v;
                    int skin=getSharedPreferences("minimal_settings",MODE_PRIVATE).getInt("playback_skin",0);
                    t.setTextColor(focused?0xffc78354:0xffaaa7a0);
                    v.setBackground(focused?bg(0xffffeadb,6):bg(0x00000000,6));
                    v.setElevation(focused?dp(3):0);
                });
            } else if(child instanceof ViewGroup) applySmartTransportColors((ViewGroup)child,accent);
        }
    }
    void applyPlaybackSkin(int skin) {
        if(!immersivePlayback||left==null||right==null||title==null)return;
        int base=panelColor;
        if(skin==0){
            left.setBackgroundColor(base);
            right.setBackgroundColor(0xfffbfaf7);
            title.setTextColor(0xff20334b);title.setShadowLayer(0,0,0,0);
            if(artist!=null){artist.setTextColor(0xffc78354);artist.setShadowLayer(0,0,0,0);}
            if(playbackNow!=null){playbackNow.setTextColor(0xffc78354);playbackNow.setShadowLayer(0,0,0,0);}
            if(playbackStereo!=null)playbackStereo.setTextColor(0xff6f7077);
            if(playbackElapsed!=null)playbackElapsed.setTextColor(0xff6f7077);
            if(playbackDuration!=null)playbackDuration.setTextColor(0xff6f7077);
            if(playbackProgress!=null){playbackProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xffc78354));playbackProgress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x338f8b83));}
        } else if(skin==1){
            left.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{Color.rgb((Color.red(base)+255)/2,(Color.green(base)+245)/2,(Color.blue(base)+235)/2),base}));
            right.setBackgroundColor(Color.rgb((Color.red(base)+255)/2,(Color.green(base)+250)/2,(Color.blue(base)+245)/2));
            // High-contrast typography for the cover-atmosphere gradient: avoid orange/navy
            // competing with saturated cover-derived colors behind the metadata.
            title.setTextColor(0xff17212b);
            title.setShadowLayer(0,0,0,0);
            if(artist!=null){artist.setTextColor(0xff874521);artist.setShadowLayer(0,0,0,0);}
            if(playbackNow!=null){playbackNow.setTextColor(0xff874521);playbackNow.setShadowLayer(0,0,0,0);}
            if(playbackStereo!=null)playbackStereo.setTextColor(0xff505963);
            if(playbackElapsed!=null)playbackElapsed.setTextColor(0xff505963);
            if(playbackDuration!=null)playbackDuration.setTextColor(0xff505963);
            if(playbackProgress!=null){playbackProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff874521));playbackProgress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x558f8b83));}
        } else applySmartPalette(base);
        if(playbackTransport!=null&&skin!=2){
            for(int i=0;i<playbackTransport.getChildCount();i++){
                View child=playbackTransport.getChildAt(i);
                if(child instanceof TextView){
                    TextView control=(TextView)child;
                    // Darker neutral keeps controls legible on the pale cover-gradient surface.
                    control.setTextColor(control.isFocused()?0xffc78354:(skin==1?0xff6f7077:0xffaaa7a0));
                    control.setOnFocusChangeListener((v,focused)->{
                        TextView t=(TextView)v;
                        int activeSkin=getSharedPreferences("minimal_settings",MODE_PRIVATE).getInt("playback_skin",0);
                        t.setTextColor(focused?0xffc78354:(activeSkin==1?0xff6f7077:0xffaaa7a0));
                        v.setBackground(focused?bg(0xffffeadb,6):bg(0x00000000,6));
                        v.setElevation(focused?dp(3):0);
                    });
                }
            }
        }
    }
    void extractColor(Bitmap b) {
        if(b==null||b.getWidth()<1||b.getHeight()<1)return;
        int[] bins=new int[4096];long[] red=new long[4096],green=new long[4096],blue=new long[4096];
        int step=Math.max(1,Math.min(b.getWidth(),b.getHeight())/96),x0=b.getWidth()/12,x1=b.getWidth()*11/12,y0=b.getHeight()/12,y1=b.getHeight()*11/12;
        for(int y=y0;y<y1;y+=step)for(int x=x0;x<x1;x+=step){
            int c=b.getPixel(x,y);float[] hsv=new float[3];Color.colorToHSV(c,hsv);if(hsv[2]<.12f)continue;
            int rr=Color.red(c),gg=Color.green(c),bb=Color.blue(c),key=((rr>>4)<<8)|((gg>>4)<<4)|(bb>>4);
            if(hsv[1]<.13f&&hsv[2]>.72f)continue;
            bins[key]++;red[key]+=rr;green[key]+=gg;blue[key]+=bb;
        }
        int best=-1;double bestScore=-1;
        for(int i=0;i<bins.length;i++)if(bins[i]>0){int avgR=(int)(red[i]/bins[i]),avgG=(int)(green[i]/bins[i]),avgB=(int)(blue[i]/bins[i]);float[] hsv=new float[3];Color.colorToHSV(Color.rgb(avgR,avgG,avgB),hsv);double score=bins[i]*(.35+hsv[1]*1.65)*(hsv[2]<.22?.35:1.0);if(score>bestScore){bestScore=score;best=i;}}
        if(best<0)return;
        int rr=(int)(red[best]/bins[best]),gg=(int)(green[best]/bins[best]),bb=(int)(blue[best]/bins[best]);
        panelColor=Color.rgb(rr,gg,bb);
        if(left!=null&&!immersivePlayback)left.setBackgroundColor(panelColor);
        if(immersivePlayback)applyPlaybackSkin(getSharedPreferences("minimal_settings",MODE_PRIVATE).getInt("playback_skin",0));
    }
    String apiError(JSONObject response) {
        String message=response.optString("message",response.optString("msg",""));
        if(message.length()>100) message=message.substring(0,100);
        int code=response.optInt("code",-1);
        return "code="+code+(message.isEmpty()?"":"，"+message);
    }
    String exceptionSummary(Exception e) {
        String message=e.getMessage();
        if(message==null || message.trim().isEmpty()) message=e.getClass().getSimpleName();
        message=message.replaceAll("[\\r\\n]+"," ").trim();
        if(message.length()>110) message=message.substring(0,110);
        return message;
    }
    void startQrLogin() {
        manualLoginMode=false;
        securityVerificationStarted=false;
        if(poller!=null){poller.shutdownNow();poller=null;}
        if(securityPoller!=null){securityPoller.shutdownNow();securityPoller=null;}
        if(qr!=null){qr.setVisibility(View.VISIBLE);qr.setImageDrawable(null);}
        if(status!=null)status.setText("正在向网易云申请登录二维码…");
        startLogin();
    }
    void startLogin() {
        if(manualLoginMode) return;
        String base=serverInput.getText().toString().trim().replaceAll("/+$","");
        if(!base.startsWith("https://")) { status.setText("请填写有效的 HTTPS API 地址"); return; }
        apiBase=base;
        getSharedPreferences("netease_session",MODE_PRIVATE).edit().putString("api_base",base).apply();
        status.setText("正在直接连接网易云官方接口…");
        securityVerificationStarted=false;
        if(securityPoller!=null) securityPoller.shutdownNow();
        io.execute(() -> {
            try {
                NeteaseEapiClient client=new NeteaseEapiClient(this);
                JSONObject k=client.qrKey();
                if(k.optInt("code",200)!=200) throw new IOException("网易云二维码密钥接口返回："+apiError(k));
                JSONObject keyData=k.optJSONObject("data");
                qrKey=k.optString("unikey","");
                if(qrKey.isEmpty() && keyData!=null) {
                    qrKey=keyData.optString("unikey","");
                    if(qrKey.isEmpty()) {
                        JSONObject nested=keyData.optJSONObject("data");
                        if(nested!=null) qrKey=nested.optString("unikey","");
                    }
                }
                if(qrKey.isEmpty()) {
                    String raw=k.toString();
                    if(raw.length()>420) raw=raw.substring(0,420);
                    throw new IOException("接口返回 code="+k.optInt("code",-1)+"，但响应中没有 unikey。返回内容："+raw);
                }
                String loginUrl="https://music.163.com/login?codekey="+URLEncoder.encode(qrKey,"UTF-8");
                Bitmap image=makeQrBitmap(loginUrl,560);
                if(image==null) throw new IOException("本地二维码生成失败");
                runOnUiThread(() -> { qr.setImageBitmap(image); status.setText("已直连网易云，请使用网易云音乐 APP 扫码"); });
                if(poller!=null) poller.shutdownNow();
                poller=Executors.newSingleThreadScheduledExecutor();
                poller.scheduleAtFixedRate(() -> check(base),3,3,TimeUnit.SECONDS);
            } catch(Exception e) {
                String reason=exceptionSummary(e);
                runOnUiThread(() -> status.setText("直连网易云获取二维码失败："+reason));
            }
        });
    }
    Bitmap makeQrBitmap(String value,int size) throws Exception {
        com.google.zxing.common.BitMatrix matrix=new com.google.zxing.qrcode.QRCodeWriter().encode(value,com.google.zxing.BarcodeFormat.QR_CODE,size,size);
        Bitmap bitmap=Bitmap.createBitmap(size,size,Bitmap.Config.RGB_565);
        for(int y=0;y<size;y++) for(int x=0;x<size;x++) bitmap.setPixel(x,y,matrix.get(x,y)?0xff000000:0xffffffff);
        return bitmap;
    }
    void stopQrPollingForManualLogin() {
        manualLoginMode=true;
        if(poller!=null) { poller.shutdownNow(); poller=null; }
        if(securityPoller!=null) { securityPoller.shutdownNow(); securityPoller=null; }
        securityVerificationStarted=false;
        if(qr!=null) qr.setVisibility(View.GONE);
        if(status!=null) status.setText("已暂停扫码登录，请完成所选登录方式");
    }
    void showNeteaseWebLogin() {
        final android.webkit.CookieManager cookieManager=android.webkit.CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        android.webkit.WebView web=new android.webkit.WebView(this) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                int key=event.getKeyCode();
                if(key==KeyEvent.KEYCODE_DPAD_UP || key==KeyEvent.KEYCODE_DPAD_DOWN ||
                   key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT ||
                   key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER ||
                   key==KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    if(event.getAction()==KeyEvent.ACTION_DOWN) {
                        String js=null;
                        switch(key) {
                            case KeyEvent.KEYCODE_DPAD_UP: js="window.__minimalTvMove&&window.__minimalTvMove(0,-48)"; break;
                            case KeyEvent.KEYCODE_DPAD_DOWN: js="window.__minimalTvMove&&window.__minimalTvMove(0,48)"; break;
                            case KeyEvent.KEYCODE_DPAD_LEFT: js="window.__minimalTvMove&&window.__minimalTvMove(-48,0)"; break;
                            case KeyEvent.KEYCODE_DPAD_RIGHT: js="window.__minimalTvMove&&window.__minimalTvMove(48,0)"; break;
                            default: js="window.__minimalTvClick&&window.__minimalTvClick()"; break;
                        }
                        evaluateJavascript(js,null);
                    }
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
        };
        web.setBackgroundColor(Color.WHITE);
        web.setLayerType(View.LAYER_TYPE_HARDWARE,null);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setDatabaseEnabled(true);
        web.getSettings().setLoadsImagesAutomatically(true);
        web.getSettings().setJavaScriptCanOpenWindowsAutomatically(true);
        web.getSettings().setSupportMultipleWindows(false);
        web.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        web.getSettings().setUserAgentString("Mozilla/5.0 (Linux; Android 7.1.2; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web,true);
        TextView webStatus=label("正在加载网易云官网…",12,0xffc78354);
        webStatus.setPadding(dp(8),dp(5),dp(8),dp(5));
        web.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override public void onProgressChanged(android.webkit.WebView view,int progress) {
                if(progress<100) webStatus.setText("正在打开网易云官网… "+progress+"%");
                else webStatus.setText("登录页面已加载。若未显示登录表单，请等待网页内容完成初始化。");
            }
        });
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.setWebViewClient(new android.webkit.WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(android.webkit.WebView view,String url) { return false; }
            @Override public void onPageFinished(android.webkit.WebView view,String url) {
                view.evaluateJavascript("(function(){try{if(window.__minimalTvPointer)return;window.__minimalTvPointer={x:Math.max(24,innerWidth/2),y:Math.max(24,innerHeight/2)};var p=document.createElement('div');p.id='__minimal_tv_pointer';p.style.cssText='position:fixed;z-index:2147483647;left:0;top:0;width:22px;height:22px;border:3px solid #c78354;border-radius:50%;background:rgba(255,255,255,.72);box-shadow:0 1px 8px #333;pointer-events:none;transform:translate(-50%,-50%);';document.documentElement.appendChild(p);window.__minimalTvMove=function(dx,dy){var q=window.__minimalTvPointer;q.x=Math.max(2,Math.min(innerWidth-2,q.x+dx));q.y=Math.max(2,Math.min(innerHeight-2,q.y+dy));p.style.left=q.x+'px';p.style.top=q.y+'px';};window.__minimalTvClick=function(){var q=window.__minimalTvPointer;var e=document.elementFromPoint(q.x,q.y);if(!e)return;var t=e.closest('button,a,input,textarea,select,[role=button],[onclick],.u-btn')||e;t.focus&&t.focus();['mouseover','mousemove','mousedown','mouseup','click'].forEach(function(n){t.dispatchEvent(new MouseEvent(n,{bubbles:true,cancelable:true,view:window,clientX:q.x,clientY:q.y,button:0}));});if(t.click)t.click();};p.style.left=window.__minimalTvPointer.x+'px';p.style.top=window.__minimalTvPointer.y+'px';}catch(e){}})();",null);
                cookieManager.flush();
                String c1=cookieManager.getCookie("https://music.163.com");
                String c2=cookieManager.getCookie("https://st.music.163.com");
                String all=(c1==null?"":c1)+"; "+(c2==null?"":c2);
                if(all.contains("MUSIC_U=")) {
                    webStatus.setText("已检测到登录凭证。点击下方“完成登录并导入”。");
                    status.setText("检测到网易云登录 Cookie。");
                }
            }
            @Override public void onReceivedError(android.webkit.WebView view,android.webkit.WebResourceRequest request,android.webkit.WebResourceError error) {
                if(request.isForMainFrame()) webStatus.setText("官网加载失败："+error.getDescription()+"。请检查电视网络后重试。");
            }
            @Override public void onReceivedHttpError(android.webkit.WebView view,android.webkit.WebResourceRequest request,android.webkit.WebResourceResponse response) {
                if(request.isForMainFrame() && response.getStatusCode()>=400) webStatus.setText("网易云网页返回 HTTP "+response.getStatusCode()+"。");
            }
        });
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setMinimumHeight(dp(420));
        box.addView(web,new LinearLayout.LayoutParams(-1,dp(480)));
        box.addView(webStatus,new LinearLayout.LayoutParams(-1,dp(34)));
        web.loadUrl("https://music.163.com/#/login");
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle("网易云官方网页登录")
            .setView(box).setPositiveButton("完成登录并导入",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
            cookieManager.flush();
            String c1=cookieManager.getCookie("https://music.163.com");
            String c2=cookieManager.getCookie("https://st.music.163.com");
            String all=(c1==null?"":c1)+"; "+(c2==null?"":c2);
            String musicU=extractCookieValue(all,"MUSIC_U");
            if(musicU.isEmpty()) {
                new android.app.AlertDialog.Builder(this).setMessage("尚未检测到 MUSIC_U 登录凭证。请先在网页中完成网易云登录，再点击此按钮。").setPositiveButton("继续登录",null).show();
                return;
            }
            saveImportedNeteaseCookie(all);
            dialog.dismiss();
            status.setText("正在验证网页登录状态…");
            restoreSessionOrLogin();
        }));
        dialog.show();
        dialog.getWindow().setLayout((int)(getResources().getDisplayMetrics().widthPixels*0.90),(int)(getResources().getDisplayMetrics().heightPixels*0.90));
        web.postDelayed(() -> { web.requestFocus(); web.evaluateJavascript("(function(){try{if(window.__minimalTvPointer)return;window.__minimalTvPointer={x:Math.max(24,innerWidth/2),y:Math.max(24,innerHeight/2)};var p=document.createElement('div');p.id='__minimal_tv_pointer';p.style.cssText='position:fixed;z-index:2147483647;left:0;top:0;width:22px;height:22px;border:3px solid #c78354;border-radius:50%;background:rgba(255,255,255,.72);box-shadow:0 1px 8px #333;pointer-events:none;transform:translate(-50%,-50%);';document.documentElement.appendChild(p);window.__minimalTvMove=function(dx,dy){var q=window.__minimalTvPointer;q.x=Math.max(2,Math.min(innerWidth-2,q.x+dx));q.y=Math.max(2,Math.min(innerHeight-2,q.y+dy));p.style.left=q.x+'px';p.style.top=q.y+'px';};window.__minimalTvClick=function(){var q=window.__minimalTvPointer;var e=document.elementFromPoint(q.x,q.y);if(!e)return;var t=e.closest('button,a,input,textarea,select,[role=button],[onclick],.u-btn')||e;t.focus&&t.focus();['mouseover','mousemove','mousedown','mouseup','click'].forEach(function(n){t.dispatchEvent(new MouseEvent(n,{bubbles:true,cancelable:true,view:window,clientX:q.x,clientY:q.y,button:0}));});if(t.click)t.click();};p.style.left=window.__minimalTvPointer.x+'px';p.style.top=window.__minimalTvPointer.y+'px';}catch(e){}})();",null); },350);
    }
    String extractCookieValue(String cookies,String name) {
        for(String part:cookies.split(";")) {
            String p=part.trim();
            if(p.startsWith(name+"=")) return p.substring(name.length()+1);
        }
        return "";
    }
    void saveImportedNeteaseCookie(String raw) {
        java.util.LinkedHashMap<String,String> values=new java.util.LinkedHashMap<>();
        String old=getSharedPreferences("netease_session",MODE_PRIVATE).getString("cookie","");
        for(String source:new String[]{old,raw}) for(String part:source.split(";")) {
            String p=part.trim(); int eq=p.indexOf('=');
            if(eq>0) values.put(p.substring(0,eq).trim(),p.substring(eq+1).trim());
        }
        StringBuilder merged=new StringBuilder();
        for(java.util.Map.Entry<String,String> e:values.entrySet()) {
            if(merged.length()>0) merged.append("; ");
            merged.append(e.getKey()).append("=").append(e.getValue());
        }
        getSharedPreferences("netease_session",MODE_PRIVATE).edit().putString("cookie",merged.toString())
            .putLong("saved_at",System.currentTimeMillis()).apply();
    }
    void showCookieImportDialog() {
        EditText input=new EditText(this);
        input.setMinLines(3);input.setGravity(Gravity.TOP|Gravity.LEFT);
        input.setHint("粘贴网易云登录 Cookie（必须包含 MUSIC_U=...）");
        new android.app.AlertDialog.Builder(this).setTitle("导入网易云 Cookie").setView(input)
            .setPositiveButton("验证并导入",(d,w)->{
                String value=input.getText().toString().trim();
                if(extractCookieValue(value,"MUSIC_U").isEmpty()) {
                    status.setText("导入失败：Cookie 中没有 MUSIC_U");
                    return;
                }
                saveImportedNeteaseCookie(value);
                status.setText("正在验证导入的登录状态…");
                restoreSessionOrLogin();
            }).setNegativeButton("取消",null).show();
    }
    void showPasswordLogin(boolean email) {
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20),dp(8),dp(20),0);
        EditText account=new EditText(this);
        account.setSingleLine(true);
        account.setTextSize(16);
        account.setHint(email?"手机号（中国大陆）或网易云邮箱":"中国大陆手机号");
        account.setInputType(email
            ? android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            : android.text.InputType.TYPE_CLASS_PHONE);
        account.setFocusable(true);
        account.setFocusableInTouchMode(true);
        form.addView(account,new LinearLayout.LayoutParams(-1,dp(52)));

        if(email) {
            EditText password=new EditText(this);
            password.setSingleLine(true);
            password.setTextSize(16);
            password.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            password.setHint("网易云密码");
            password.setFocusable(true);
            password.setFocusableInTouchMode(true);
            LinearLayout.LayoutParams passLp=new LinearLayout.LayoutParams(-1,dp(52));
            passLp.topMargin=dp(10);
            form.addView(password,passLp);
            android.app.AlertDialog loginDialog=new android.app.AlertDialog.Builder(this)
                .setTitle("网易云账号登录")
                .setView(form)
                .setPositiveButton("登录",null)
                .setNegativeButton("取消",null)
                .create();
            loginDialog.setOnShowListener(d->{
                loginDialog.getButton(-1).setOnClickListener(v->{
                    String identity=account.getText().toString().trim();
                    String secret=password.getText().toString();
                    if(identity.isEmpty()||secret.isEmpty()){
                        status.setText("请输入账号和密码");
                        return;
                    }
                    boolean isPhone=!identity.contains("@") && identity.replaceAll("[^0-9]","").length()>=7;
                    loginDialog.dismiss();
                    performPasswordLogin(!isPhone,identity,secret);
                });
                account.requestFocus();
            });
            loginDialog.show();
        } else {
            TextView sendCode=actionText("发送验证码");
            LinearLayout.LayoutParams sendLp=new LinearLayout.LayoutParams(-1,dp(46));
            sendLp.topMargin=dp(12);
            form.addView(sendCode,sendLp);
            android.app.AlertDialog captchaDialog=new android.app.AlertDialog.Builder(this)
                .setTitle("手机号验证码登录")
                .setView(form)
                .setNegativeButton("取消",null)
                .create();
            sendCode.setOnClickListener(v->{
                String phone=account.getText().toString().trim();
                if(phone.isEmpty()) {
                    status.setText("请先输入中国大陆手机号");
                    account.requestFocus();
                    return;
                }
                sendPhoneCaptcha(phone);
            });
            captchaDialog.setOnShowListener(d->account.requestFocus());
            captchaDialog.show();
        }
    }
    String normalizeMainlandPhone(String input) {
        String digits=input.replaceAll("[^0-9]","");
        if(digits.startsWith("0086")) digits=digits.substring(4);
        else if(digits.startsWith("86") && digits.length()>11) digits=digits.substring(2);
        return digits;
    }
    void sendPhoneCaptcha(String input) {
        String phone=normalizeMainlandPhone(input);
        if(phone.length()!=11 || !phone.startsWith("1")) { status.setText("请输入有效的中国大陆手机号"); return; }
        status.setText("正在发送短信验证码…");
        io.execute(()->{
            try {
                JSONObject result=get(apiBase+"/captcha/sent?phone="+URLEncoder.encode(phone,"UTF-8")+"&ctcode=86&timestamp="+System.currentTimeMillis());
                int sendCode = result.optInt("code",0);
                if(sendCode == -462) {
                    runOnUiThread(() -> status.setText("网易云暂时拦截了短信验证码请求（-462），验证码并未发送。已停止自动二维码验证；请稍后重试，或使用已登录账号 Cookie 导入。"));
                    return;
                }
                if(sendCode!=200) throw new IOException(result.optString("message",result.optString("msg","验证码发送失败")));
                runOnUiThread(()->showPhoneCaptchaDialog(phone));
            } catch(Exception e) {
                String message=e.getMessage()==null?"验证码发送失败":e.getMessage();
                runOnUiThread(()->status.setText("验证码发送失败："+message));
            }
        });
    }
    void showPhoneCaptchaDialog(String phone) {
        EditText captcha=new EditText(this);
        captcha.setSingleLine(true); captcha.setTextSize(18); captcha.setInputType(2); captcha.setHint("输入短信验证码");
        new android.app.AlertDialog.Builder(this).setTitle("验证码已发送至 +86 "+phone)
            .setView(captcha)
            .setPositiveButton("登录",(dialog,which)->performPhoneCaptchaLogin(phone,captcha.getText().toString().trim()))
            .setNegativeButton("取消",null).show();
        status.setText("验证码已发送，请输入短信验证码");
    }
    void performPhoneCaptchaLogin(String phone,String captcha) {
        if(captcha.isEmpty()) { status.setText("请输入短信验证码"); return; }
        status.setText("正在验证并登录…");
        io.execute(()->{
            try {
                JSONObject verified=get(apiBase+"/captcha/verify?phone="+URLEncoder.encode(phone,"UTF-8")+"&captcha="+URLEncoder.encode(captcha,"UTF-8")+"&ctcode=86&timestamp="+System.currentTimeMillis());
                int verifyCode = verified.optInt("code",0);
                if(verifyCode == -462) {
                    pendingPhoneCaptchaPhone = phone;
                    pendingPhoneCaptchaCode = captcha;
                    startSecurityVerification(verified, apiBase);
                    return;
                }
                if(verifyCode!=200) throw new IOException(verified.optString("message",verified.optString("msg","验证码不正确或已过期")));
                JSONObject result=get(apiBase+"/login/cellphone?phone="+URLEncoder.encode(phone,"UTF-8")+"&captcha="+URLEncoder.encode(captcha,"UTF-8")+"&countrycode=86&timestamp="+System.currentTimeMillis());
                int loginCode = result.optInt("code",0);
                if(loginCode == -462) {
                    pendingPhoneCaptchaPhone = phone;
                    pendingPhoneCaptchaCode = captcha;
                    startSecurityVerification(result, apiBase);
                    return;
                }
                if(loginCode!=200) throw new IOException(result.optString("message",result.optString("msg","登录未成功")));
                JSONObject accountInfo=get(apiBase+"/user/account");
                JSONObject profile=accountInfo.optJSONObject("profile");
                String nickname=profile==null?"网易云账号":profile.optString("nickname","网易云账号");
                if(profile!=null) accountUid=profile.optLong("userId",0);
                String name=nickname;
                runOnUiThread(()->{ showLoggedIn(name); status.setText("登录成功："+name); });
            } catch(Exception e) {
                String message=e.getMessage()==null?"登录失败":e.getMessage();
                runOnUiThread(()->status.setText("手机号验证码登录失败："+message));
            }
        });
    }
    void performPasswordLogin(boolean email,String account,String password) {
        if(account.isEmpty()||password.isEmpty()){status.setText("请输入账号和密码");return;}
        status.setText("正在登录网易云音乐…");
        io.execute(()->{
            try{
                String endpoint=email?"/login?email=":"/login/cellphone?phone=";
                String query=URLEncoder.encode(account,"UTF-8")+"&password="+URLEncoder.encode(password,"UTF-8");
                JSONObject result=get(apiBase+endpoint+query+"&timestamp="+System.currentTimeMillis());
                int code=result.optInt("code",0);
                if(code == -462) {
                    pendingPasswordLogin = true;
                    pendingPasswordLoginEmail = email;
                    pendingPasswordAccount = account;
                    pendingPasswordSecret = password;
                    runOnUiThread(() -> status.setText("网易云要求完成安全验证，正在生成验证二维码…"));
                    startSecurityVerification(result, apiBase);
                    return;
                }
                if(code!=200)throw new IOException(result.optString("message",result.optString("msg","登录未成功，服务端未接受账号信息")));
                JSONObject accountInfo=get(apiBase+"/user/account");
                JSONObject profile=accountInfo.optJSONObject("profile");
                String nickname=profile==null?"网易云账号":profile.optString("nickname","网易云账号");
                if(profile!=null)accountUid=profile.optLong("userId",0);
                String name=nickname;
                runOnUiThread(()->{showLoggedIn(name);status.setText("登录成功："+name);});
            }catch(Exception e){
                String message=e.getMessage()==null?"登录失败":e.getMessage();
                runOnUiThread(()->status.setText("登录失败："+message));
            }
        });
    }
    void searchSongs() {
        String base=apiBase;
        String keyword=searchInput.getText().toString().trim();
        if(!base.startsWith("https://") || keyword.isEmpty()) { playbackState.setText("请输入歌曲名称"); return; }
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
                        final int queuePosition=i;
                        JSONObject song=songs.optJSONObject(i); if(song==null) continue;
                        long id=song.optLong("id"); String name=song.optString("name","未知歌曲");
                        JSONArray ar=song.optJSONArray("artists"); if(ar==null)ar=song.optJSONArray("ar"); String singer="";
                        if(ar!=null) for(int j=0;j<ar.length();j++) { JSONObject a=ar.optJSONObject(j); if(a!=null){if(!singer.isEmpty())singer+=" / "; singer+=a.optString("name","");} }
                        JSONObject album=song.optJSONObject("album"); if(album==null) album=song.optJSONObject("al");
                        final String art=album==null?song.optString("picUrl",song.optString("coverImgUrl","")):album.optString("picUrl",album.optString("blurPicUrl",""));
                        LinearLayout item=new LinearLayout(this);
                        item.setOrientation(LinearLayout.HORIZONTAL);
                        item.setGravity(Gravity.CENTER_VERTICAL);
                        item.setPadding(dp(10),dp(9),dp(10),dp(9));
                        item.setBackground(bg(0x00000000,8));
                        ImageView thumb=new ImageView(this);
                        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        thumb.setBackground(bg(0xffeee9e1,6));
                        item.addView(thumb,new LinearLayout.LayoutParams(dp(34),dp(34)));
                        if(art.startsWith("http")) loadSmallArtwork(art,thumb);
                        LinearLayout textCol=new LinearLayout(this);
                        textCol.setOrientation(LinearLayout.VERTICAL);
                        textCol.setPadding(dp(13),0,0,0);
                        TextView homeSearchSongTitle=label(name,15,0xff20334b);setPlaybackMixedText(homeSearchSongTitle,name);textCol.addView(homeSearchSongTitle);
                        TextView artistLine=label(singer,9,0xff99948b);
                        LinearLayout.LayoutParams artistLp=new LinearLayout.LayoutParams(-1,-2);
                        artistLp.topMargin=dp(3); textCol.addView(artistLine,artistLp);
                        item.addView(textCol,new LinearLayout.LayoutParams(0,-2,1));
                        item.setFocusable(true); item.setClickable(true);
                        item.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                        applyTvFocus(item,false);
                        item.setOnClickListener(v -> setSearchQueue(songs, queuePosition));
                        item.setOnKeyListener((v,keyCode,event)->{
                            if(event.getAction()==KeyEvent.ACTION_UP && (keyCode==KeyEvent.KEYCODE_DPAD_CENTER || keyCode==KeyEvent.KEYCODE_ENTER || keyCode==KeyEvent.KEYCODE_NUMPAD_ENTER)){
                                v.performClick(); return true;
                            }
                            return false;
                        });
                        LinearLayout.LayoutParams itemLp=new LinearLayout.LayoutParams(-1,-2);
                        itemLp.bottomMargin=dp(5); results.addView(item,itemLp);
                    }
                    playbackState.setText("找到 "+songs.length()+" 首歌曲，点击曲目播放");
                });
            } catch(Exception e) { runOnUiThread(() -> playbackState.setText("搜索失败：检查 API 服务")); }
        });
    }
    void searchMvs(){
        String keyword=searchInput.getText().toString().trim();
        if(keyword.isEmpty()){playbackState.setText("请输入 MV 关键词");return;}
        playbackState.setText("正在搜索 MV…");results.removeAllViews();
        io.execute(()->{try{
            JSONObject response=get(apiBase+"/search?keywords="+URLEncoder.encode(keyword,"UTF-8")+"&type=1004&limit=20");
            JSONObject result=response.optJSONObject("result");
            JSONArray mvs=result==null?new JSONArray():result.optJSONArray("mvs");
            runOnUiThread(()->{
                results.removeAllViews();
                if(mvs==null||mvs.length()==0){playbackState.setText("没有找到 MV");return;}
                for(int i=0;i<mvs.length();i++){
                    JSONObject mv=mvs.optJSONObject(i);if(mv==null)continue;
                    long id=mv.optLong("id");String name=mv.optString("name","MV");
                    String artistName=mv.optString("artistName","");
                    TextView row=label(name+"  ·  "+artistName,14,0xff20334b);
                    row.setPadding(dp(5),dp(9),dp(5),dp(9));
                    row.setOnClickListener(v->playMv(id,name,artistName));
                    results.addView(row,new LinearLayout.LayoutParams(-1,-2));
                }
                playbackState.setText("找到 "+mvs.length()+" 个 MV，选择播放");
            });
        }catch(Exception e){runOnUiThread(()->playbackState.setText("MV 搜索失败"));}});
    }
    void playMv(long id,String name,String artistName){
        if(id<=0)return;playbackState.setText("正在获取 MV 地址…");
        io.execute(()->{try{
            JSONObject response=get(apiBase+"/mv/url?id="+id+"&r=1080");
            JSONObject data=response.optJSONObject("data");
            String url=data==null?"":data.optString("url","");
            if(url.isEmpty()){runOnUiThread(()->playbackState.setText("MV 暂不可播放或无版权地址"));return;}
            runOnUiThread(()->{
                try{
                    if(player==null)player=new ExoPlayer.Builder(this).build();
                    player.setMediaItem(MediaItem.fromUri(url));player.prepare();player.play();
                    setPlaybackMixedText(title,name);setPlaybackMixedText(artist,artistName+" · MV");playbackState.setText("正在播放 MV");
                }catch(Exception e){playbackState.setText("MV 播放器初始化失败");}
            });
        }catch(Exception e){runOnUiThread(()->playbackState.setText("MV 地址暂不可用"));}});
    }
    void loadSubscribedPodcasts(){
        playbackState.setText("正在读取我的播客…");results.removeAllViews();
        io.execute(()->{try{
            JSONArray combined=new JSONArray();
            java.util.HashSet<Long> seen=new java.util.HashSet<>();
            try{
                JSONObject own=get(apiBase+"/user/audio?uid="+accountUid);
                JSONArray created=own.optJSONArray("data");
                if(created==null)created=own.optJSONArray("djRadios");
                if(created==null){JSONObject data=own.optJSONObject("data");if(data!=null)created=data.optJSONArray("djRadios");}
                if(created!=null)for(int i=0;i<created.length();i++){JSONObject radio=created.optJSONObject(i);if(radio!=null){long rid=radio.optLong("id");if(rid>0&&seen.add(rid))combined.put(radio);}}
            }catch(Exception ignored){}
            JSONObject response=get(apiBase+"/dj/sublist?limit=100&offset=0");
            JSONArray radios=response.optJSONArray("djRadios");
            if(radios==null){JSONObject data=response.optJSONObject("data");if(data!=null)radios=data.optJSONArray("djRadios");}
            if(radios!=null)for(int i=0;i<radios.length();i++){JSONObject radio=radios.optJSONObject(i);if(radio!=null){long rid=radio.optLong("id");if(rid>0&&seen.add(rid))combined.put(radio);}}
            final JSONArray items=combined;
            runOnUiThread(()->{results.removeAllViews();
                TextView search=label("⌕  搜索更多播客",13,0xffc78354);search.setPadding(dp(8),dp(8),dp(8),dp(8));search.setFocusable(true);search.setClickable(true);search.setOnClickListener(v->{podcastSearchMode=true;if(searchInput!=null){searchInput.setText("");searchInput.setHint("输入播客名称");searchInput.requestFocus();}});results.addView(search,new LinearLayout.LayoutParams(-1,-2));
                if(items.length()==0){playbackState.setText("暂时没有创建或订阅的播客");return;}
                for(int i=0;i<items.length();i++){JSONObject radio=items.optJSONObject(i);if(radio==null)continue;long rid=radio.optLong("id");String name=radio.optString("name","播客");JSONObject dj=radio.optJSONObject("dj");String author=dj==null?"":dj.optString("nickname","");String pic=radio.optString("picUrl",radio.optString("coverUrl",""));
                    LinearLayout item=new LinearLayout(this);item.setGravity(Gravity.CENTER_VERTICAL);item.setPadding(dp(6),0,dp(6),0);item.setFocusable(true);item.setClickable(true);applyTvFocus(item,false);
                    ImageView cover=new ImageView(this);cover.setScaleType(ImageView.ScaleType.CENTER_CROP);cover.setBackground(bg(0xffeee9e1,6));item.addView(cover,new LinearLayout.LayoutParams(dp(28),dp(28)));if(pic.startsWith("http"))loadSmallArtwork(pic,cover);
                    LinearLayout names=new LinearLayout(this);names.setOrientation(LinearLayout.VERTICAL);names.setGravity(Gravity.CENTER_VERTICAL);names.setPadding(dp(11),0,0,0);names.addView(label(name,12,0xff20334b));names.addView(label(author,9,0xff99948b));item.addView(names,new LinearLayout.LayoutParams(0,-2,1));
                    item.setOnClickListener(v->loadPodcastPrograms(rid,name,pic));results.addView(item,new LinearLayout.LayoutParams(-1,dp(36)));
                }
                playbackState.setText("我的播客 · "+items.length()+" 个（含自建与订阅）");
            });
        }catch(Exception e){runOnUiThread(()->playbackState.setText("读取播客失败："+exceptionSummary(e)));}});
    }
    void searchPodcasts() {
        podcastSearchMode=false;
        String base=apiBase;
        String keyword=searchInput.getText().toString().trim();
        if(!base.startsWith("https://") || keyword.isEmpty()) { playbackState.setText("请输入播客关键词"); return; }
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
                        item.setOnLongClickListener(v -> {
                            new android.app.AlertDialog.Builder(this).setTitle(name)
                                .setItems(new String[]{"订阅播客","取消订阅"},(dialog,choice)->{
                                    int t=choice==0?1:0;
                                    io.execute(()->{try{
                                        JSONObject subResult=get(apiBase+"/dj/sub?rid="+rid+"&t="+t);
                                        boolean ok=subResult.optInt("code",0)==200;
                                        runOnUiThread(()->playbackState.setText(ok?(t==1?"已提交订阅":"已取消订阅"):"订阅操作失败"));
                                    }catch(Exception e){runOnUiThread(()->playbackState.setText("播客订阅接口暂不可用"));}});
                                }).setNegativeButton("关闭",null).show();
                            return true;
                        });
                        results.addView(item,new LinearLayout.LayoutParams(-1,-2));
                    }
                    playbackState.setText("找到 "+radios.length()+" 个播客，点击查看节目");
                });
            } catch(Exception e) { runOnUiThread(() -> playbackState.setText("播客搜索失败：检查 API 服务")); }
        });
    }
    void openPodcastHome(long rid,String radioName){
        playbackState.setText("正在打开播客主页…");
        io.execute(()->{try{JSONObject response=get(apiBase+"/dj/detail?rid="+rid);JSONObject data=response.optJSONObject("data");if(data==null)data=response.optJSONObject("dj");String name=data==null?radioName:data.optString("name",radioName);String cover=data==null?"":data.optString("picUrl","");runOnUiThread(()->loadPodcastPrograms(rid,name,cover));}catch(Exception e){runOnUiThread(()->playbackState.setText("播客主页暂时无法打开"));}});
    }
    void loadPodcastPrograms(long rid,String radioName,String art) {
        playbackState.setText("正在读取播客节目…");results.removeAllViews();
        io.execute(() -> {
            try {
                JSONObject response=get(apiBase+"/dj/program?rid="+rid+"&limit=30");
                JSONArray programs=response.optJSONArray("programs");
                JSONObject radioDetail=null;String hostName="";
                try{radioDetail=get(apiBase+"/dj/detail?rid="+rid);JSONObject dj=radioDetail.optJSONObject("data");if(dj==null)dj=radioDetail.optJSONObject("dj");if(dj!=null){JSONObject owner=dj.optJSONObject("dj");hostName=owner==null?dj.optString("nickname",""):owner.optString("nickname","");}}catch(Exception ignored){}
                final String podcastHost=hostName;
                runOnUiThread(() -> {
                    results.removeAllViews();
                    if(programs==null || programs.length()==0) { playbackState.setText("该播客暂时没有可用节目"); return; }
                    queueIds.clear();queueNames.clear();queueArtists.clear();queueArts.clear();queuePodcastProgramIds.clear();shufflePlayedIds.clear();podcastQueueActive=true;queueIndex=0;
                    for(int i=0;i<programs.length();i++) {
                        JSONObject qProgram=programs.optJSONObject(i);if(qProgram==null)continue;JSONObject qMain=qProgram.optJSONObject("mainSong");long qSong=qMain==null?0:qMain.optLong("id");if(qSong<=0)continue;
                        String qName=qProgram.optString("name","播客单集");String qArt=qProgram.optString("coverUrl",qProgram.optString("picUrl",art));
                        queueIds.add(qSong);queueNames.add(qName);queueArtists.add(podcastHost);queueArts.add(qArt==null?"":qArt);queuePodcastProgramIds.add(qProgram.optLong("id"));
                    }
                    if(queueIds.isEmpty()){podcastQueueActive=false;playbackState.setText("节目列表没有可播放音频");return;}
                    for(int i=0;i<programs.length();i++){
                        JSONObject program=programs.optJSONObject(i); if(program==null) continue;
                        JSONObject main=program.optJSONObject("mainSong");
                        long songId=main==null?0:main.optLong("id");
                        String name=program.optString("name","播客节目");
                        long duration=program.optLong("duration");
                        String episodeArt=program.optString("coverUrl",program.optString("picUrl",art));
                        LinearLayout item=new LinearLayout(this);item.setGravity(Gravity.CENTER_VERTICAL);item.setPadding(dp(6),dp(6),dp(6),dp(6));item.setFocusable(true);item.setClickable(true);applyTvFocus(item,false);
                        ImageView cover=new ImageView(this);cover.setScaleType(ImageView.ScaleType.CENTER_CROP);cover.setBackground(bg(0xffeee9e1,7));item.addView(cover,new LinearLayout.LayoutParams(dp(48),dp(48)));if(episodeArt!=null&&episodeArt.startsWith("http"))loadSmallArtwork(episodeArt,cover);
                        LinearLayout details=new LinearLayout(this);details.setOrientation(LinearLayout.VERTICAL);details.setPadding(dp(10),0,0,0);LinearLayout episodeTitleLine=new LinearLayout(this);episodeTitleLine.setOrientation(LinearLayout.HORIZONTAL);episodeTitleLine.setGravity(Gravity.CENTER_VERTICAL);TextView episodeTitle=label(name,13,0xff20334b);fitTitleText(episodeTitle,6,13);episodeTitleLine.addView(episodeTitle,new LinearLayout.LayoutParams(0,-2,1));long podcastProgramId=program.optLong("id");episodeTitleLine.setTag("podcast:"+podcastProgramId+":"+songId);TextView playingMark=label("▶",14,0xffc78354);playingMark.setGravity(Gravity.CENTER_VERTICAL);playingMark.setVisibility(isCurrentPodcastProgram(podcastProgramId,songId)?View.VISIBLE:View.GONE);episodeTitleLine.addView(playingMark,new LinearLayout.LayoutParams(-2,-2));details.addView(episodeTitleLine,new LinearLayout.LayoutParams(-1,-2));details.addView(label(duration>0?(duration/60000)+" 分钟":"播客单集",11,0xff99948b));item.addView(details,new LinearLayout.LayoutParams(0,-2,1));
                        item.setOnClickListener(v -> {
                            if(songId>0){int selected=queueIds.indexOf(songId);if(selected>=0)queueIndex=selected;currentPodcastRadioId=rid;currentPodcastName=radioName;currentPodcastHost=podcastHost;currentPodcastProgramId=program.optLong("id");currentIsPodcast=true;playSong(songId,name,podcastHost,episodeArt);}
                            else playbackState.setText("此节目没有可用的标准音频资源");
                        });
                        results.addView(item,new LinearLayout.LayoutParams(-1,-2));
                    }
                    playbackState.setText("播客："+radioName+" · "+programs.length()+" 集");
                });
            } catch(Exception e) { runOnUiThread(() -> playbackState.setText("读取播客节目失败："+exceptionSummary(e))); }
        });
    }
    void loadLibrary(String label,String endpoint) {
        String path=endpoint;
        if(endpoint.equals("/user/playlist"))path+="?uid="+accountUid+"&limit=100&offset=0";
        if(endpoint.equals("/likelist"))path+="?uid="+accountUid;
        if(endpoint.equals("/user/record"))path+="?uid="+accountUid+"&type=1";
        final String requestPath=path;
        final int libraryToken=++libraryRequestToken;
        io.execute(() -> {
            try {
                // Never reuse an old persisted playlist-list response after login.
                // Fetch the current account's playlists and cache only a valid result.
                String cacheKey="library_v2:"+requestPath;
                JSONObject response=endpoint.equals("/user/playlist")?null:getFastListResponse(cacheKey);
                if(response==null){
                    response=get(apiBase+requestPath);
                    if(response.optInt("code",200)==200)saveFastListResponse(cacheKey,response);
                }
                if(endpoint.equals("/likelist")) {
                    JSONArray ids=response.optJSONArray("ids");
                    if(ids==null) ids=response.optJSONArray("data");
                    if(ids!=null && ids.length()>0) {
                        // The /likelist response is the authoritative order. Do not merge it
                        // with a previously remembered order: that stale order can survive
                        // navigation and reshuffle the visible "liked songs" page.
                        java.util.ArrayList<Long> fetchedOrder=new java.util.ArrayList<>();
                        java.util.HashSet<Long> uniqueLikedIds=new java.util.HashSet<>();
                        for(int oi=0;oi<ids.length();oi++){Object value=ids.opt(oi);long sid=value instanceof JSONObject?((JSONObject)value).optLong("id"):ids.optLong(oi);if(sid>0&&uniqueLikedIds.add(sid))fetchedOrder.add(sid);}
                        JSONArray sortedIds=new JSONArray();
                        for(Long sid:fetchedOrder)sortedIds.put(sid);
                        ids=sortedIds;
                        StringBuilder joined=new StringBuilder();
                        for(int i=0;i<ids.length();i++) {
                            Object value=ids.opt(i);
                            long songId=value instanceof JSONObject?((JSONObject)value).optLong("id"):ids.optLong(i);
                            if(songId>0){if(joined.length()>0)joined.append(",");joined.append(songId);}
                        }
                        if(joined.length()>0) {
                            JSONObject details=get(apiBase+"/song/detail?ids="+joined);
                            JSONArray detailSongs=details.optJSONArray("songs");
                            if(detailSongs!=null) {
                                java.util.HashMap<Long,JSONObject> byId=new java.util.HashMap<>();
                                for(int j=0;j<detailSongs.length();j++){JSONObject song=detailSongs.optJSONObject(j);if(song!=null)byId.put(song.optLong("id"),song);}
                                JSONArray ordered=new JSONArray();
                                for(int j=0;j<ids.length();j++){Object value=ids.opt(j);long songId=value instanceof JSONObject?((JSONObject)value).optLong("id"):ids.optLong(j);JSONObject song=byId.get(songId);if(song!=null)ordered.put(song);}
                                JSONObject orderedResponse=new JSONObject();orderedResponse.put("songs",ordered);response=orderedResponse;
                            } else response=details;
                        }
                    }
                }
                JSONArray array=null;
                String[] keys={"dailySongs","recommend","playlist","playlists","songs","list","records","artists","albums","data"};
                for(String key:keys) {
                    Object value=response.opt(key);
                    if(value instanceof JSONArray) { array=(JSONArray)value; break; }
                    if(value instanceof JSONObject) {
                        JSONObject nested=(JSONObject)value;
                        for(String inner:keys) { JSONArray a=nested.optJSONArray(inner); if(a!=null){array=a;break;} }
                    }
                    if(array!=null) break;
                }
                final JSONArray items=array;
                runOnUiThread(() -> {
                    if(libraryToken!=libraryRequestToken)return;
                    podcastQueueActive=false;currentIsPodcast=false;queuePodcastProgramIds.clear();
                    // A playlist overview contains playlist summaries, not playable tracks.
                    // Never replace the actual playback queue with playlist IDs.
                    if(!endpoint.equals("/user/playlist")){
                        queueIds.clear();queueNames.clear();queueArtists.clear();queueArts.clear();queueIndex=0;shufflePlayedIds.clear();
                    }
                    if(!endpoint.equals("/user/playlist") && items!=null) for(int qi=0;qi<items.length();qi++) {
                        JSONObject song=items.optJSONObject(qi);if(song==null)continue;
                        JSONObject nested=song.optJSONObject("song");if(nested!=null)song=nested;
                        long qid=song.optLong("id",song.optLong("resourceId",0));if(qid<=0)continue;
                        String qname=song.optString("name",song.optString("title","未命名歌曲")),qsinger="";
                        JSONArray qar=song.optJSONArray("ar");if(qar==null)qar=song.optJSONArray("artists");
                        if(qar!=null)for(int qj=0;qj<qar.length();qj++){JSONObject qa=qar.optJSONObject(qj);if(qa!=null){if(!qsinger.isEmpty())qsinger+=" / ";qsinger+=qa.optString("name","");}}
                        JSONObject qal=song.optJSONObject("al");if(qal==null)qal=song.optJSONObject("album");
                        String qart=qal==null?song.optString("picUrl",song.optString("coverImgUrl","")):qal.optString("picUrl",qal.optString("blurPicUrl",""));
                        queueIds.add(qid);queueNames.add(qname);queueArtists.add(qsinger);queueArts.add(qart);
                    }
                    results.removeAllViews();
                    if(items==null || items.length()==0) { playbackState.setText(label+"暂无内容或接口暂不可用"); return; }
                    for(int i=0;i<items.length();i++) {
                        JSONObject item=items.optJSONObject(i); if(item==null) continue;
                        JSONObject nested=item.optJSONObject("song"); if(nested!=null)item=nested;
                        long id=item.optLong("id",item.optLong("resourceId",0));
                        String name=item.optString("name",item.optString("title","未命名"));
                        JSONArray artists=item.optJSONArray("ar"); if(artists==null)artists=item.optJSONArray("artists");
                        String singer="";
                        if(artists!=null) for(int j=0;j<artists.length();j++){JSONObject a=artists.optJSONObject(j);if(a!=null){if(!singer.isEmpty())singer+=" / ";singer+=a.optString("name","");}}
                        JSONObject album=item.optJSONObject("al");if(album==null)album=item.optJSONObject("album");
                        String art=album==null?item.optString("coverImgUrl",item.optString("picUrl",item.optString("cover",""))):album.optString("picUrl",album.optString("blurPicUrl",item.optString("coverImgUrl","")));
                        final long sid=id; final String sn=name; final String ss=singer; final String sa=art;
                        LinearLayout row=new LinearLayout(this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(dp(6),0,dp(6),0);
                        row.setBackground(bg(0x00000000,8));
                        ImageView thumb=new ImageView(this);
                        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        thumb.setAdjustViewBounds(false);
                        thumb.setCropToPadding(true);
                        thumb.setBackground(bg(0xffeee9e1,6));
                        thumb.setClipToOutline(true);
                        LinearLayout.LayoutParams thumbLp=new LinearLayout.LayoutParams(dp(32),dp(32));
                        thumbLp.gravity=Gravity.CENTER_VERTICAL;
                        row.addView(thumb,thumbLp);
                        if(sa.startsWith("http")) loadSmallArtwork(sa,thumb);
                        LinearLayout textCol=new LinearLayout(this);
                        textCol.setOrientation(LinearLayout.VERTICAL);
                        textCol.setPadding(dp(13),0,0,0);
                        TextView songTitle=label(name,12,0xff20334b);setPlaybackMixedText(songTitle,name);fitTitleText(songTitle,6,12);
                        TextView playingMark=label("▶ 正在播放",11,0xffc78354);
                        playingMark.setGravity(Gravity.CENTER_VERTICAL);
                        TextView songArtist=label(singer.isEmpty()?"":singer,9,0xff99948b);
                        LinearLayout titleLine=new LinearLayout(this);titleLine.setOrientation(LinearLayout.HORIZONTAL);titleLine.setGravity(Gravity.CENTER_VERTICAL);
                        titleLine.addView(songTitle,new LinearLayout.LayoutParams(0,-2,1));
                        titleLine.setTag(endpoint.equals("/user/playlist")?"playlist:"+sid:"song:"+sid);
                        TextView homePlayingMark=label("▶",14,0xffc78354);homePlayingMark.setVisibility(View.GONE);titleLine.addView(homePlayingMark,new LinearLayout.LayoutParams(-2,-2));
                        homePlayingMark.setVisibility(endpoint.equals("/user/playlist")?(sid==currentPlaybackPlaylistId&&currentPlaybackPlaylistId>0?View.VISIBLE:View.GONE):(isCurrentSong(sid)?View.VISIBLE:View.GONE));
                        textCol.addView(titleLine);
                        LinearLayout.LayoutParams artistLp=new LinearLayout.LayoutParams(-1,-2);
                        artistLp.topMargin=dp(0);textCol.addView(songArtist,artistLp);
                        row.addView(textCol,new LinearLayout.LayoutParams(0,-2,1));
                        row.setFocusable(true);
                        row.setFocusableInTouchMode(false);
                        row.setClickable(true);
                        row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                        applyTvFocus(row,false);
                        row.setOnLongClickListener(v -> {if(sid>0)showSongQueueActions(sid,sn,ss,sa);return true;});
                        row.setOnClickListener(v -> {
                            if(sid<=0){playbackState.setText("此项目暂不能打开");return;}
                            if(endpoint.equals("/recommend/resource") || endpoint.equals("/user/playlist") || endpoint.equals("/toplist")) loadPlaylist(sid,sn);
                            else { int selected=queueIds.indexOf(sid);if(selected>=0)queueIndex=selected;playSong(sid,sn,ss,sa); }
                        });
                        row.setOnKeyListener((v,keyCode,event)->{
                            if(event.getAction()==KeyEvent.ACTION_UP && (keyCode==KeyEvent.KEYCODE_DPAD_CENTER || keyCode==KeyEvent.KEYCODE_ENTER || keyCode==KeyEvent.KEYCODE_NUMPAD_ENTER)){
                                v.performClick(); return true;
                            }
                            return false;
                        });
                        LinearLayout.LayoutParams rowLp=new LinearLayout.LayoutParams(-1,dp(36));
                        rowLp.bottomMargin=0;
                        results.addView(row,rowLp);
                    }
                    playbackState.setText(label+" · "+items.length()+" 项");
                });
            } catch(Exception e) { runOnUiThread(() -> {if(libraryToken==libraryRequestToken)playbackState.setText(label+"加载失败："+exceptionSummary(e));}); }
        });
    }
    void showPlaylistManager() {
        String[] actions={"创建歌单","管理我的歌单（删除）","刷新我的歌单"};
        new android.app.AlertDialog.Builder(this).setTitle("歌单管理")
            .setItems(actions,(dialog,which)->{
                if(which==0) createPlaylistDialog();
                else loadOwnedPlaylists(which==1);
            }).setNegativeButton("关闭",null).show();
    }
    void createPlaylistDialog() {
        EditText nameInput=new EditText(this); nameInput.setSingleLine(true); nameInput.setHint("歌单名称");
        new android.app.AlertDialog.Builder(this).setTitle("创建歌单").setView(nameInput)
            .setPositiveButton("创建",(d,w)->{
                String name=nameInput.getText().toString().trim(); if(name.isEmpty())return;
                io.execute(()->{try{
                    JSONObject r=get(apiBase+"/playlist/create?name="+URLEncoder.encode(name,"UTF-8")+"&privacy=10");
                    boolean ok=r.optInt("code",0)==200;
                    runOnUiThread(()->playbackState.setText(ok?"歌单已创建":"创建失败："+r.optString("message","接口拒绝")));
                }catch(Exception e){runOnUiThread(()->playbackState.setText("创建歌单失败"));}});
            }).setNegativeButton("取消",null).show();
    }
    void loadOwnedPlaylists(boolean allowDelete) {
        if(accountUid<=0){playbackState.setText("账号资料尚未读取");return;}
        playbackState.setText("正在读取我的歌单…");
        io.execute(()->{try{
            JSONObject r=get(apiBase+"/user/playlist?uid="+accountUid+"&limit=100");
            JSONArray list=r.optJSONArray("playlist");
            runOnUiThread(()->{
                if(list==null||list.length()==0){playbackState.setText("没有读取到歌单");return;}
                String[] names=new String[list.length()];
                for(int i=0;i<list.length();i++){JSONObject p=list.optJSONObject(i);names[i]=p==null?"歌单":p.optString("name","歌单");}
                new android.app.AlertDialog.Builder(this).setTitle(allowDelete?"选择要删除的歌单":"我的歌单")
                    .setItems(names,(d,index)->{
                        JSONObject p=list.optJSONObject(index);if(p==null)return;
                        long id=p.optLong("id");String n=p.optString("name","歌单");
                        if(allowDelete){
                            new android.app.AlertDialog.Builder(this).setTitle("删除歌单？").setMessage(n)
                                .setPositiveButton("删除",(x,y)->io.execute(()->{try{
                                    JSONObject result=get(apiBase+"/playlist/delete?id="+id);
                                    runOnUiThread(()->playbackState.setText(result.optInt("code",0)==200?"已提交删除":"删除失败"));
                                }catch(Exception e){runOnUiThread(()->playbackState.setText("删除失败"));}}))
                                .setNegativeButton("取消",null).show();
                        } else loadPlaylist(id,n);
                    }).setNegativeButton("关闭",null).show();
            });
        }catch(Exception e){runOnUiThread(()->playbackState.setText("读取歌单失败"));}});
    }
    void loadPlaylist(long id,String name) {
        podcastQueueActive=false;queuePodcastProgramIds.clear();currentIsPodcast=false;
        currentPlaylistId=id; currentPlaylistName=name;
        if(homeHeading!=null)homeHeading.setText(name);
        if(playlistHeading!=null)playlistHeading.setText(name);
        final int playlistToken=++playlistRequestToken;
        if(playlistLoadingOverlay!=null) playlistLoadingOverlay.setVisibility(View.VISIBLE);
        io.execute(() -> {
            try {
                // Cache the already ordered playlist, not the raw API response. This
                // avoids a second detail request on every return-key re-entry.
                String cacheKey="playlist_ordered_v2:"+id;
                JSONObject response=getFastListResponse(cacheKey);
                JSONArray songs=response==null?null:response.optJSONArray("songs");
                if(songs==null) {
                    response=get(apiBase+"/playlist/track/all?id="+id+"&limit=100&offset=0");
                    songs=response.optJSONArray("songs");
                    if(songs!=null) {
                        try {
                            JSONObject detail=get(apiBase+"/playlist/detail?id="+id);
                            JSONObject playlist=detail.optJSONObject("playlist");
                            JSONArray trackIds=playlist==null?null:playlist.optJSONArray("trackIds");
                            if(trackIds!=null&&trackIds.length()>0) {
                                java.util.HashMap<Long,JSONObject> byId=new java.util.HashMap<>();
                                for(int i=0;i<songs.length();i++){JSONObject item=songs.optJSONObject(i);if(item!=null)byId.put(item.optLong("id"),item);}
                                JSONArray ordered=new JSONArray();
                                java.util.HashSet<Long> added=new java.util.HashSet<>();
                                for(int i=0;i<trackIds.length();i++){
                                    JSONObject ref=trackIds.optJSONObject(i);
                                    long trackId=ref==null?trackIds.optLong(i):ref.optLong("id");
                                    JSONObject item=byId.get(trackId);
                                    if(item!=null&&added.add(trackId))ordered.put(item);
                                }
                                for(int i=0;i<songs.length();i++){
                                    JSONObject item=songs.optJSONObject(i);
                                    long trackId=item==null?0:item.optLong("id");
                                    if(item!=null&&added.add(trackId))ordered.put(item);
                                }
                                if(ordered.length()>0)songs=ordered;
                            }
                        } catch(Exception ignoredOrderLookup) {}
                        JSONObject orderedResponse=new JSONObject();
                        orderedResponse.put("songs",songs);
                        saveFastListResponse(cacheKey,orderedResponse);
                    }
                }
                final JSONArray list=songs;
                runOnUiThread(() -> {
                    if(playlistToken!=playlistRequestToken)return;
                    if(playlistLoadingOverlay!=null) playlistLoadingOverlay.setVisibility(View.GONE);
                    results.removeAllViews();
                    if(list==null || list.length()==0){playbackState.setText("歌单暂无歌曲");return;}
                    // Browsing a playlist must not replace the active playback queue.
                    // Spotify-style shuffle action at the top of each playlist page.
                    LinearLayout shuffleButton=new LinearLayout(this);shuffleButton.setOrientation(LinearLayout.HORIZONTAL);shuffleButton.setGravity(Gravity.CENTER);shuffleButton.setPadding(dp(9),0,dp(9),0);
                     shuffleButton.setBackground(bg(0xffc78354,24));
                     TextView shuffleIcon=label("↻",14,0xffffffff);shuffleIcon.setGravity(Gravity.CENTER);shuffleIcon.setIncludeFontPadding(false);
                     TextView shuffleText=label("随机播放",11,0xffffffff);shuffleText.setGravity(Gravity.CENTER);shuffleText.setIncludeFontPadding(false);
                     shuffleButton.addView(shuffleIcon,new LinearLayout.LayoutParams(-2,-1));
                     LinearLayout.LayoutParams shuffleTextLp=new LinearLayout.LayoutParams(-2,-1);shuffleTextLp.leftMargin=dp(4);shuffleButton.addView(shuffleText,shuffleTextLp);
                     shuffleButton.setFocusable(true);
                    shuffleButton.setClickable(true);
                    applyTvFocus(shuffleButton,false);
                    shuffleButton.setOnClickListener(v -> {currentPlaybackPlaylistId=currentPlaylistId;setPlaybackQueueFromSongs(list,0);startShuffleFromCurrentQueue();});
                    LinearLayout.LayoutParams shuffleLp=new LinearLayout.LayoutParams(-2,dp(23));
                    shuffleLp.topMargin=0;shuffleLp.bottomMargin=dp(2);
                    results.addView(shuffleButton,shuffleLp);
                    for(int i=0;i<list.length();i++){
                        JSONObject song=list.optJSONObject(i);if(song==null)continue;
                        long sid=song.optLong("id");String sn=song.optString("name","歌曲");
                        JSONArray ar=song.optJSONArray("ar");String singer="";
                        if(ar!=null)for(int j=0;j<ar.length();j++){JSONObject a=ar.optJSONObject(j);if(a!=null){if(!singer.isEmpty())singer+=" / ";singer+=a.optString("name","");}}
                        JSONObject al=song.optJSONObject("al");String art=al==null?"":al.optString("picUrl","");
                        final String ss=singer;
                        LinearLayout row=new LinearLayout(this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(dp(8),dp(2),dp(8),dp(2));
                        row.setBackground(bg(0x00000000,8));
                        row.setFocusable(true);row.setFocusableInTouchMode(false);row.setClickable(true);
                        row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                        ImageView thumb=new ImageView(this);
                        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        thumb.setBackground(bg(0xffeee9e1,6));
                        row.addView(thumb,new LinearLayout.LayoutParams(dp(32),dp(32)));
                        if(art.startsWith("http"))thumb.setTag("pending:"+art);
                        LinearLayout textCol=new LinearLayout(this);
                        textCol.setOrientation(LinearLayout.VERTICAL);
                        textCol.setPadding(dp(13),0,0,0);
                        LinearLayout titleLine=new LinearLayout(this);titleLine.setOrientation(LinearLayout.HORIZONTAL);titleLine.setGravity(Gravity.CENTER_VERTICAL);
                        TextView playlistSongTitle=label(sn,13,0xff20334b);setPlaybackMixedText(playlistSongTitle,sn);fitTitleText(playlistSongTitle,6,13);
                        titleLine.addView(playlistSongTitle,new LinearLayout.LayoutParams(0,-2,1));
                        titleLine.setTag("song:"+sid);TextView playlistPlayingMark=label("▶",14,0xffc78354);playlistPlayingMark.setVisibility(isCurrentSong(sid)?View.VISIBLE:View.GONE);titleLine.addView(playlistPlayingMark,new LinearLayout.LayoutParams(-2,-2));
                        textCol.addView(titleLine);
                        TextView artistLine=label(singer,12,0xff99948b);
                        LinearLayout.LayoutParams artistLp=new LinearLayout.LayoutParams(-1,-2);artistLp.topMargin=dp(1);
                        textCol.addView(artistLine,artistLp);
                        row.addView(textCol,new LinearLayout.LayoutParams(0,-2,1));
                        applyTvFocus(row,false);
                        row.setOnClickListener(v -> {currentPlaybackPlaylistId=currentPlaylistId;setPlaybackQueueFromSongs(list,sid);int qi=queueIds.indexOf(sid);if(qi>=0)queueIndex=qi;playSong(sid,sn,ss,art);});
                        row.setOnLongClickListener(v -> {showSongQueueActions(sid,sn,ss,art);return true;});
                        row.setOnKeyListener((v,keyCode,event)->{
                            if(event.getAction()==KeyEvent.ACTION_UP && (keyCode==KeyEvent.KEYCODE_DPAD_CENTER || keyCode==KeyEvent.KEYCODE_ENTER || keyCode==KeyEvent.KEYCODE_NUMPAD_ENTER)){
                                v.performClick();return true;
                            }
                            return false;
                        });
                        LinearLayout.LayoutParams rowLp=new LinearLayout.LayoutParams(-1,dp(38));rowLp.bottomMargin=0;
                        results.addView(row,rowLp);
                    }
                    playbackState.setText(name+" · "+list.length()+" 首");
                    if(libraryScroll!=null)libraryScroll.post(this::loadVisiblePlaylistArtwork);
                });
            } catch(Exception e){runOnUiThread(() -> {if(playlistToken==playlistRequestToken){if(playlistLoadingOverlay!=null)playlistLoadingOverlay.setVisibility(View.GONE);playbackState.setText("歌单读取失败");}});}
        });
    }
    void setPlaybackQueueFromSongs(JSONArray songs,long selectedSongId){
        podcastQueueActive=false;currentIsPodcast=false;queuePodcastProgramIds.clear();queueIds.clear();queueNames.clear();queueArtists.clear();queueArts.clear();shufflePlayedIds.clear();queueIndex=-1;
        if(songs!=null)for(int i=0;i<songs.length();i++){
            JSONObject song=songs.optJSONObject(i);if(song==null)continue;long id=song.optLong("id");if(id<=0)continue;
            String name=song.optString("name",song.optString("title","歌曲"));String singer="";
            JSONArray artists=song.optJSONArray("ar");if(artists==null)artists=song.optJSONArray("artists");
            if(artists!=null)for(int j=0;j<artists.length();j++){JSONObject artist=artists.optJSONObject(j);if(artist!=null){if(!singer.isEmpty())singer+=" / ";singer+=artist.optString("name","");}}
            JSONObject album=song.optJSONObject("al");if(album==null)album=song.optJSONObject("album");
            queueIds.add(id);queueNames.add(name);queueArtists.add(singer);queueArts.add(album==null?song.optString("picUrl",""):album.optString("picUrl",album.optString("blurPicUrl","")));
        }
        if(selectedSongId>0)queueIndex=queueIds.indexOf(selectedSongId);
    }
    void setSearchQueue(JSONArray songs,int selectedIndex) {
        podcastQueueActive=false;queuePodcastProgramIds.clear();currentIsPodcast=false;
        queueIds.clear(); queueNames.clear(); queueArtists.clear(); queueArts.clear();
        shufflePlayedIds.clear();
        if(songs!=null) for(int i=0;i<songs.length();i++) {
            JSONObject song=songs.optJSONObject(i); if(song==null) continue;
            long id=song.optLong("id"); if(id<=0) continue;
            String name=song.optString("name","未知歌曲");
            JSONArray ar=song.optJSONArray("artists"); if(ar==null)ar=song.optJSONArray("ar"); String singer="";
            if(ar!=null) for(int j=0;j<ar.length();j++) {
                JSONObject a=ar.optJSONObject(j); if(a!=null) { if(!singer.isEmpty()) singer+=" / "; singer+=a.optString("name",""); }
            }
            JSONObject album=song.optJSONObject("album"); if(album==null)album=song.optJSONObject("al");
            String art=album==null?"":album.optString("picUrl","");
            queueIds.add(id); queueNames.add(name); queueArtists.add(singer); queueArts.add(art);
        }
        queueIndex=Math.max(0,Math.min(selectedIndex,queueIds.size()-1));
        if(queueIds.isEmpty()) { playbackState.setText("没有可播放的歌曲"); return; }
        playSong(queueIds.get(queueIndex),queueNames.get(queueIndex),queueArtists.get(queueIndex),queueArts.get(queueIndex));
    }
    void enqueueAndPlay(long id,String name,String singer,String art){podcastQueueActive=false;queuePodcastProgramIds.clear();currentIsPodcast=false;queueIds.clear();queueNames.clear();queueArtists.clear();queueArts.clear();shufflePlayedIds.clear();queueIds.add(id);queueNames.add(name);queueArtists.add(singer);queueArts.add(art);queueIndex=0;playSong(id,name,singer,art);}
    void startShuffleFromCurrentQueue(){
        if(queueIds.isEmpty()){if(playbackState!=null)playbackState.setText("当前歌单没有可播放的歌曲");return;}
        shuffleEnabled=true;
        shufflePlayedIds.clear();
        if(queueIds.size()==1){queueIndex=0;}
        else {
            int selected=java.util.concurrent.ThreadLocalRandom.current().nextInt(queueIds.size());
            queueIndex=selected;
        }
        long id=queueIds.get(queueIndex);
        shufflePlayedIds.add(id);
        if(playbackState!=null)playbackState.setText("随机播放：当前歌单 · 尽量避免重复");
        playSong(id,queueNames.get(queueIndex),queueArtists.get(queueIndex),queueArts.get(queueIndex));
    }
    void toggleShuffle(){
        shuffleEnabled=!shuffleEnabled;
        shufflePlayedIds.clear();
        if(shuffleEnabled && currentSongId>0) shufflePlayedIds.add(currentSongId);
        if(playbackState!=null) playbackState.setText(shuffleEnabled?"随机播放：当前列表（尽量避免重复）":"随机播放：关闭");
    }
    int nextShuffleIndex(){
        if(queueIds.size()<=1) return queueIndex;
        java.util.ArrayList<Integer> candidates=new java.util.ArrayList<>();
        for(int i=0;i<queueIds.size();i++) if(!shufflePlayedIds.contains(queueIds.get(i)) && i!=queueIndex) candidates.add(i);
        if(candidates.isEmpty()){
            shufflePlayedIds.clear();
            if(currentSongId>0) shufflePlayedIds.add(currentSongId);
            for(int i=0;i<queueIds.size();i++) if(i!=queueIndex) candidates.add(i);
        }
        return candidates.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(candidates.size()));
    }
    void playQueueStep(int delta){
        if(queueIds.isEmpty()){playbackState.setText("播放队列为空");return;}
        if(shuffleEnabled && delta>0 && queueIds.size()>1) queueIndex=nextShuffleIndex();
        else queueIndex=(queueIndex+delta+queueIds.size())%queueIds.size();
        playSong(queueIds.get(queueIndex),queueNames.get(queueIndex),queueArtists.get(queueIndex),queueArts.get(queueIndex));
    }
    void updatePlaybackModeControl(){
        String[] icons={"⇥","⟳","↻¹","⤨","♫"};
        String[] descriptions={"顺序播放","列表循环","单曲循环","当前列表随机播放","网易云心动模式"};
        int mode=Math.max(0,Math.min(4,playbackModeIndex));
        if(repeatTrackView!=null){
            repeatTrackView.setText(icons[mode]);repeatTrackView.setTextSize(19);
            repeatTrackView.setTextColor(mode==4?0xffe34b55:0xffaaa7a0);
            if(modeCaptionView!=null)modeCaptionView.setText(descriptions[mode]);
            repeatTrackView.setContentDescription("播放模式："+descriptions[mode]+"；按下切换");
        }
        if(playbackState!=null)playbackState.setText("播放模式："+descriptions[mode]);
    }
    void cycleRepeat(){cycleRepeat(1);}
    void cycleRepeat(int direction){
        int next=(playbackModeIndex+(direction>=0?1:4))%5;
        if(heartModeEnabled && next!=4){
            heartModeEnabled=false;
            if(heartTrackView!=null)setFavoriteIcon(false);
        }
        playbackModeIndex=next;
        if(next==4){
            if(!heartModeEnabled)startHeartMode();
            else updatePlaybackModeControl();
            return;
        }
        if(next==3){
            shuffleEnabled=true;
            shufflePlayedIds.clear();
            if(currentSongId>0)shufflePlayedIds.add(currentSongId);
        }else{
            shuffleEnabled=false;
            shufflePlayedIds.clear();
        }
        repeatMode=next==0?Player.REPEAT_MODE_OFF:next==1?Player.REPEAT_MODE_ALL:next==2?Player.REPEAT_MODE_ONE:Player.REPEAT_MODE_OFF;
        if(player!=null)player.setRepeatMode(Player.REPEAT_MODE_OFF);
        updatePlaybackModeControl();
    }
    void showSongQueueActions(long id,String name,String singer,String art){
        if(id<=0)return;
        final android.app.Dialog dialog=new android.app.Dialog(this);
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12),dp(10),dp(12),dp(9));
        panel.setBackground(bg(0xfffbfaf7,16));
        TextView heading=label(name,15,0xff20334b);heading.setMaxLines(1);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);panel.addView(heading,new LinearLayout.LayoutParams(-1,dp(34)));
        TextView addNext=label("＋   添加到下一首",14,0xff20334b);
        addNext.setGravity(Gravity.CENTER_VERTICAL);addNext.setPadding(dp(10),0,dp(10),0);addNext.setFocusable(true);addNext.setClickable(true);
        panel.addView(addNext,new LinearLayout.LayoutParams(-1,dp(42)));
        TextView playNow=label("▶   立即播放",14,0xff20334b);
        playNow.setGravity(Gravity.CENTER_VERTICAL);playNow.setPadding(dp(10),0,dp(10),0);playNow.setFocusable(true);playNow.setClickable(true);
        panel.addView(playNow,new LinearLayout.LayoutParams(-1,dp(42)));
        TextView cancel=label("取消",12,0xffa19a90);cancel.setGravity(Gravity.CENTER);cancel.setFocusable(true);cancel.setClickable(true);
        panel.addView(cancel,new LinearLayout.LayoutParams(-1,dp(32)));
        addNext.setOnClickListener(v->{
            int insertAt=queueIndex>=0?Math.min(queueIndex+1,queueIds.size()):queueIds.size();
            queueIds.add(insertAt,id);queueNames.add(insertAt,name);queueArtists.add(insertAt,singer);queueArts.add(insertAt,art);
            if(playbackState!=null)playbackState.setText("已加入下一首播放");
            dialog.dismiss();
        });
        playNow.setOnClickListener(v->{
            int pos=queueIds.indexOf(id);
            if(pos<0){queueIds.add(id);queueNames.add(name);queueArtists.add(singer);queueArts.add(art);pos=queueIds.size()-1;}
            queueIndex=pos;playSong(id,name,singer,art);dialog.dismiss();
        });
        cancel.setOnClickListener(v->dialog.dismiss());
        for(View v:new View[]{addNext,playNow,cancel})applyTvFocus(v,false);
        dialog.setContentView(panel);
        dialog.setOnShowListener(x->{android.view.Window w=dialog.getWindow();if(w!=null){w.setBackgroundDrawableResource(android.R.color.transparent);w.setLayout(dp(270),-2);w.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);android.view.WindowManager.LayoutParams lp=w.getAttributes();lp.y=dp(28);w.setAttributes(lp);}});
        dialog.show();
        if(dialog.getWindow()!=null){dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);dialog.getWindow().setLayout(dp(270),-2);dialog.getWindow().setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);android.view.WindowManager.LayoutParams lp=dialog.getWindow().getAttributes();lp.y=dp(28);dialog.getWindow().setAttributes(lp);}
        addNext.requestFocus();
    }
    void enrichQueueMetadata(){
        if(queueMetadataLoading||queueIds.isEmpty())return;
        queueMetadataLoading=true;
        final java.util.ArrayList<Long> idsSnapshot=new java.util.ArrayList<>(queueIds);
        io.execute(()->{
            java.util.HashMap<Long,JSONObject> detailsById=new java.util.HashMap<>();
            try{
                for(int start=0;start<idsSnapshot.size();start+=40){
                    StringBuilder ids=new StringBuilder();
                    for(int i=start;i<Math.min(start+40,idsSnapshot.size());i++){if(ids.length()>0)ids.append(",");ids.append(idsSnapshot.get(i));}
                    JSONObject response=get(apiBase+"/song/detail?ids="+ids);
                    JSONArray songs=response.optJSONArray("songs");
                    if(songs!=null)for(int i=0;i<songs.length();i++){JSONObject song=songs.optJSONObject(i);if(song!=null)detailsById.put(song.optLong("id"),song);}
                }
            }catch(Exception ignored){}
            runOnUiThread(()->{
                for(int i=0;i<idsSnapshot.size()&&i<queueIds.size();i++){
                    if(!idsSnapshot.get(i).equals(queueIds.get(i)))continue;
                    JSONObject song=detailsById.get(idsSnapshot.get(i));if(song==null)continue;
                    String name=song.optString("name","");JSONArray artists=song.optJSONArray("ar");StringBuilder singer=new StringBuilder();
                    if(artists!=null)for(int j=0;j<artists.length();j++){JSONObject a=artists.optJSONObject(j);if(a!=null){if(singer.length()>0)singer.append(" / ");singer.append(a.optString("name",""));}}
                    JSONObject album=song.optJSONObject("al");String art=album==null?"":album.optString("picUrl",album.optString("blurPicUrl",""));
                    if(name!=null&&!name.trim().isEmpty())queueNames.set(i,name);
                    if(singer.length()>0)queueArtists.set(i,singer.toString());
                    if(art!=null&&!art.isEmpty())queueArts.set(i,art);
                }
                queueMetadataLoading=false;
                if(queuePanel!=null){((android.view.ViewGroup)getWindow().getDecorView()).removeView(queuePanel);queuePanel=null;showQueue();}
            });
        });
    }
    void showQueue(){
        if(queueNames.isEmpty() && currentSongId>0){
            queueIds.clear();queueNames.clear();queueArtists.clear();queueArts.clear();queuePodcastProgramIds.clear();
            queueIds.add(currentSongId);
            String nowName=title==null?"正在播放":title.getText().toString();
            String nowArtist=artist==null?"":artist.getText().toString();
            if(nowName.trim().isEmpty()||"未知歌曲".equals(nowName))nowName="正在播放的歌曲";
            if(nowArtist.trim().isEmpty()||"未知歌曲".equals(nowArtist))nowArtist="正在获取歌曲信息";
            queueNames.add(nowName);queueArtists.add(nowArtist);queueArts.add("");queueIndex=0;
        }
        if(queueNames.isEmpty()){playbackState.setText("当前没有可显示的播放曲目");return;}
        boolean needsMetadata=false;for(int qi=0;qi<queueNames.size();qi++)if(queueNames.get(qi)==null||queueNames.get(qi).trim().isEmpty()||"未知歌曲".equals(queueNames.get(qi))||"未命名歌曲".equals(queueNames.get(qi))){needsMetadata=true;break;}
        if(needsMetadata&&!queueMetadataLoading)enrichQueueMetadata();
        if(queuePanel!=null){((android.view.ViewGroup)getWindow().getDecorView()).removeView(queuePanel);queuePanel=null;return;}
        queuePanel=new FrameLayout(this);
        GradientDrawable queueSurface=bg(0xffeee9e1,16);queueSurface.setStroke(dp(1),0xffd9d0c5);queuePanel.setBackground(queueSurface);
        queuePanel.setElevation(dp(18));
        FrameLayout.LayoutParams panelLp=new FrameLayout.LayoutParams(dp(440),dp(390),Gravity.BOTTOM|Gravity.RIGHT);
        panelLp.setMargins(0,0,dp(28),dp(28));
        ((android.view.ViewGroup)getWindow().getDecorView()).addView(queuePanel,panelLp);
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14),dp(12),dp(14),dp(8));
        queuePanel.addView(content,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView headingText=label("当前播放列表  ·  "+queueNames.size()+" 首",15,0xff20334b);
        headingText.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        heading.addView(headingText,new LinearLayout.LayoutParams(0,dp(34),1));
        TextView close=label("收起  ×",12,0xffc78354);close.setGravity(Gravity.CENTER);close.setFocusable(true);close.setClickable(true);
        close.setPadding(dp(8),dp(6),dp(8),dp(6));heading.addView(close,new LinearLayout.LayoutParams(-2,dp(34)));
        close.setOnClickListener(v->{if(queuePanel!=null){((android.view.ViewGroup)getWindow().getDecorView()).removeView(queuePanel);queuePanel=null;}});
        content.addView(heading);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);scroll.addView(list);
        content.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        for(int i=0;i<queueNames.size();i++){
            final int position=i;
            LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(6),dp(4),dp(6),dp(4));row.setFocusable(true);row.setClickable(true);row.setBackground(bg(0xffe5ded4,8));
            ImageView imageView=new ImageView(this);imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            imageView.setBackground(bg(0xffd8d0c5,6));row.addView(imageView,new LinearLayout.LayoutParams(dp(34),dp(34)));
            String artwork=queueArts.get(i);if(artwork!=null&&!artwork.isEmpty())loadSmallArtwork(artwork,imageView);
            LinearLayout labels=new LinearLayout(this);labels.setOrientation(LinearLayout.VERTICAL);labels.setPadding(dp(10),0,0,0);
            boolean playing=i==queueIndex||queueIds.get(i)==currentSongId;
            TextView queueTitle=label((playing?"♫  ":"")+queueNames.get(i),13,playing?0xff76513b:0xff182a40);
            queueTitle.setMaxLines(1);queueTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            labels.addView(queueTitle);
            TextView queueArtist=label(queueArtists.get(i),11,0xff34465b);queueArtist.setMaxLines(1);queueArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);labels.addView(queueArtist);
            row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
            applyTvFocus(row,false);
            row.setOnLongClickListener(v->{showSongQueueActions(queueIds.get(position),queueNames.get(position),queueArtists.get(position),queueArts.get(position));return true;});
            row.setOnClickListener(v->{queueIndex=position;playSong(queueIds.get(position),queueNames.get(position),queueArtists.get(position),queueArts.get(position));if(queuePanel!=null){((android.view.ViewGroup)getWindow().getDecorView()).removeView(queuePanel);queuePanel=null;}});
            list.addView(row,new LinearLayout.LayoutParams(-1,-2));
        }
        if(queueIndex>=0)scroll.post(()->{View active=list.getChildAt(Math.min(queueIndex,list.getChildCount()-1));if(active!=null)scroll.smoothScrollTo(0,active.getTop());});
        close.requestFocus();
    }
    void showSongMore(){
        new android.app.AlertDialog.Builder(this).setTitle("当前歌曲")
            .setItems(new String[]{"歌曲百科","专辑信息","播放相似歌曲"},(d,w)->{
                if(w==0)showSongEncyclopedia();
                else if(w==1)showCurrentAlbum();
                else playSimilarSongs();
            }).setNegativeButton("关闭",null).show();
    }
    void refreshCurrentPlaybackMarkers(){if(results!=null)refreshPlaybackMarkersInView(results);}
    void refreshPlaybackMarkersInView(View view){
        if(view instanceof LinearLayout){LinearLayout line=(LinearLayout)view;Object tag=line.getTag();
            if(tag instanceof String){String key=(String)tag;boolean show=false;
                if(key.startsWith("song:")){try{show=Long.parseLong(key.substring(5))==currentSongId;}catch(Exception ignored){}}
                else if(key.startsWith("playlist:")){try{show=Long.parseLong(key.substring(9))==currentPlaybackPlaylistId&&currentPlaybackPlaylistId>0;}catch(Exception ignored){}}
                else if(key.startsWith("podcast:")){try{String[] ids=key.substring(8).split(":");show=currentIsPodcast&&Long.parseLong(ids[0])==currentPodcastProgramId&&(Long.parseLong(ids[1])<=0||Long.parseLong(ids[1])==currentSongId);}catch(Exception ignored){}}
                for(int i=0;i<line.getChildCount();i++){View child=line.getChildAt(i);if(child instanceof TextView&&"▶".contentEquals(((TextView)child).getText()))child.setVisibility(show?View.VISIBLE:View.GONE);}
            }
            for(int i=0;i<line.getChildCount();i++)refreshPlaybackMarkersInView(line.getChildAt(i));
        }
    }
    boolean playlistContainsCurrentSong(JSONObject playlist){long playing=currentSongId;if(playing<=0||playlist==null)return false;JSONArray trackIds=playlist.optJSONArray("trackIds");if(trackIds==null)return false;for(int i=0;i<trackIds.length();i++){Object value=trackIds.opt(i);long id=value instanceof JSONObject?((JSONObject)value).optLong("id"):trackIds.optLong(i);if(id==playing)return true;}return false;}
    boolean isCurrentSong(long songId){return songId>0&&(songId==currentSongId||songId==currentSongId());}
    boolean isCurrentPodcastProgram(long programId,long songId){return currentIsPodcast&&programId>0&&programId==currentPodcastProgramId&&(songId<=0||isCurrentSong(songId));}
    long currentSongId(){return queueIndex>=0&&queueIndex<queueIds.size()?queueIds.get(queueIndex):0;}
    void showSongEncyclopedia(){
        long id=currentSongId();if(id<=0){playbackState.setText("请先播放一首歌曲");return;}
        playbackState.setText("正在获取歌曲百科…");
        io.execute(()->{try{
            JSONObject detail=get(apiBase+"/song/detail?ids="+id);
            JSONArray songs=detail.optJSONArray("songs");JSONObject song=songs==null?null:songs.optJSONObject(0);
            if(song==null)throw new Exception("missing song");
            String name=song.optString("name","");StringBuilder body=new StringBuilder();
            body.append("歌曲：").append(name).append("\\n");
            JSONArray artists=song.optJSONArray("ar");
            if(artists!=null)for(int i=0;i<artists.length();i++){JSONObject a=artists.optJSONObject(i);if(a!=null)body.append("歌手：").append(a.optString("name","")).append("\\n");}
            JSONObject album=song.optJSONObject("al");
            if(album!=null)body.append("专辑：").append(album.optString("name","")).append("\\n");
            body.append("歌曲 ID：").append(id);
            runOnUiThread(()->new android.app.AlertDialog.Builder(this).setTitle("歌曲百科").setMessage(body.toString()).setPositiveButton("关闭",null).show());
        }catch(Exception e){runOnUiThread(()->playbackState.setText("歌曲百科暂不可用"));}});
    }
    void openNeteasePage(String deepLink,String webLink){
        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(deepLink)));}
        catch(Exception e){try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(webLink)));}catch(Exception ignored){playbackState.setText("无法打开网易云音乐页面");}}
    }
    void openCurrentAlbumPageLegacy(){
        long id=currentSongId();if(id<=0)return;
        playbackState.setText("正在打开专辑…");
        io.execute(()->{try{
            JSONObject detail=get(apiBase+"/song/detail?ids="+id);
            JSONArray songs=detail.optJSONArray("songs");
            JSONObject song=songs==null?null:songs.optJSONObject(0);
            JSONObject al=song==null?null:song.optJSONObject("al");
            long albumId=al==null?0:al.optLong("id");
            if(albumId<=0)throw new Exception("album missing");
            JSONObject response=get(apiBase+"/album?id="+albumId);
            JSONObject album=response.optJSONObject("album");
            JSONArray tracks=album==null?null:album.optJSONArray("songs");
            String name=album==null?"专辑":album.optString("name","专辑");
            runOnUiThread(()->{
                String[] labels=new String[tracks==null?0:tracks.length()];
                for(int i=0;i<labels.length;i++){JSONObject s=tracks.optJSONObject(i);labels[i]=s==null?"歌曲":s.optString("name","歌曲");}
                new android.app.AlertDialog.Builder(this).setTitle(name).setItems(labels,(d,w)->{if(tracks!=null)playAlbumTracks(tracks);}).setNegativeButton("关闭",null).show();
            });
        }catch(Exception e){runOnUiThread(()->playbackState.setText("专辑页面暂不可用"));}});
    }
    void openCurrentArtist(){
        if(currentIsPodcast&&currentPodcastRadioId>0){openPodcastHome(currentPodcastRadioId,currentPodcastName);return;}
        long id=currentSongId(); if(id<=0)return;
        playbackState.setText("正在加载歌手页面…");
        io.execute(()->{try{
            JSONObject detail=get(apiBase+"/song/detail?ids="+id);
            JSONArray songs=detail.optJSONArray("songs"); JSONObject song=songs==null?null:songs.optJSONObject(0);
            JSONArray artists=song==null?null:song.optJSONArray("ar");
            JSONObject first=artists==null||artists.length()==0?null:artists.optJSONObject(0);
            long artistId=first==null?0:first.optLong("id");
            if(artistId<=0)throw new IOException("artist missing");
            JSONObject response=get(apiBase+"/artist/songs?id="+artistId+"&order=hot&limit=50&offset=0");
            JSONArray tracks=response.optJSONArray("songs");
            if(tracks==null || tracks.length()==0) {
                JSONObject topSongs=get(apiBase+"/artist/top/song?id="+artistId);
                tracks=topSongs.optJSONArray("songs");
                if(tracks==null || tracks.length()==0) tracks=topSongs.optJSONArray("hotSongs");
            }
            JSONObject albumResponse=get(apiBase+"/artist/album?id="+artistId+"&limit=50&offset=0");
            // NeteaseCloudMusicApi returns hotAlbums at the response root, not inside artist.
            JSONArray albums=albumResponse.optJSONArray("hotAlbums");
            if(albums==null) albums=albumResponse.optJSONArray("albums");
            if(albums==null) {
                JSONObject albumArtist=albumResponse.optJSONObject("artist");
                if(albumArtist!=null) albums=albumArtist.optJSONArray("hotAlbums");
            }
            String name=first.optString("name","歌手");
            final JSONArray artistTracks=tracks;
            final JSONArray artistAlbums=albums;
            runOnUiThread(()->{embeddedBackStack.clear();showEmbeddedArtistPage(name,artistTracks,artistAlbums);});
        }catch(Exception e){runOnUiThread(()->playbackState.setText("歌手页面暂不可用"));}});
    }
    void showEmbeddedArtistPage(String name,JSONArray tracks,JSONArray albums){
        showEmbeddedMusicPage(name,"歌手",tracks);
        if(tracks!=null && tracks.length()>8){
            TextView moreSongs=actionText("显示更多歌曲");
            LinearLayout.LayoutParams moreLp=new LinearLayout.LayoutParams(-2,dp(36));
            moreLp.topMargin=dp(3);moreLp.bottomMargin=dp(8);
            results.addView(moreSongs,moreLp);
            moreSongs.setOnClickListener(v->{
                embeddedBackStack.add(()->showEmbeddedArtistPage(name,tracks,albums));
                showEmbeddedMusicPage(name+" · 全部歌曲","全部歌曲",tracks);
            });
        }
        TextView heading=label("专辑与发行作品",16,0xff344052);
        heading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,dp(38));hp.topMargin=dp(14);
        results.addView(heading,hp);
        if(albums==null || albums.length()==0){
            results.addView(label("暂时没有可显示的专辑",12,0xff99948b),new LinearLayout.LayoutParams(-1,dp(30)));
            return;
        }
        for(int i=0;i<albums.length();i++){
            JSONObject album=albums.optJSONObject(i);if(album==null)continue;
            long albumId=album.optLong("id");
            String albumName=album.optString("name","未知专辑");
            String artwork=album.optString("picUrl",album.optString("blurPicUrl",""));
            long publishTime=album.optLong("publishTime",0);
            String year=publishTime>0?new java.text.SimpleDateFormat("yyyy",java.util.Locale.US).format(new java.util.Date(publishTime)):"";
            int songCount=album.optInt("size",0);
            String meta=(year.isEmpty()?"":year+"  ·  ")+(songCount>0?songCount+" 首":"专辑");
            LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(9),dp(8),dp(9),dp(8));row.setBackground(bg(0xfff4f0e9,8));
            ImageView art=new ImageView(this);art.setScaleType(ImageView.ScaleType.CENTER_CROP);art.setBackground(bg(0xffe7e1d8,6));
            row.addView(art,new LinearLayout.LayoutParams(dp(58),dp(58)));
            if(artwork.startsWith("http"))loadSmallArtwork(artwork,art);
            LinearLayout info=new LinearLayout(this);info.setOrientation(LinearLayout.VERTICAL);info.setPadding(dp(12),0,0,0);
            TextView albumTitle=label(albumName,14,0xff20334b);albumTitle.setMaxLines(2);albumTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            info.addView(albumTitle);
            TextView albumMeta=label(meta,11,0xff99948b);
            LinearLayout.LayoutParams metaLp=new LinearLayout.LayoutParams(-1,-2);metaLp.topMargin=dp(4);info.addView(albumMeta,metaLp);
            row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            row.setFocusable(true);row.setClickable(true);row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);applyTvFocus(row,false);
            row.setOnClickListener(v->{embeddedBackStack.add(()->showEmbeddedArtistPage(name,tracks,albums));openArtistAlbum(albumId);});
            LinearLayout.LayoutParams rowLp=new LinearLayout.LayoutParams(-1,-2);rowLp.bottomMargin=dp(7);results.addView(row,rowLp);
        }
    }
    JSONArray fetchAlbumTracks(long albumId) throws Exception {
        JSONObject response=get(apiBase+"/album?id="+albumId);
        JSONObject album=response.optJSONObject("album");
        JSONArray tracks=album==null?null:album.optJSONArray("songs");
        if(tracks==null||tracks.length()==0)tracks=response.optJSONArray("songs");
        // The current upstream API does not provide /album/songs.
        // /album?id already returns the album payload and its songs when available.
        return tracks;
    }
    void openArtistAlbum(long albumId){
        if(albumId<=0)return;
        io.execute(()->{try{
            JSONObject response=get(apiBase+"/album?id="+albumId);
            JSONObject album=response.optJSONObject("album");
            JSONArray tracks=album==null?null:album.optJSONArray("songs");
            if(tracks==null||tracks.length()==0)tracks=response.optJSONArray("songs");
            if(tracks==null||tracks.length()==0)tracks=fetchAlbumTracks(albumId);
            final JSONArray albumTracks=tracks;
            String name=album==null?"专辑":album.optString("name","专辑");
            runOnUiThread(()->showEmbeddedMusicPage(name,"专辑",albumTracks));
        }catch(Exception e){runOnUiThread(()->playbackState.setText("专辑暂不可用"));}});
    }
    void openCurrentAlbumPage(){
        if(currentIsPodcast&&currentPodcastRadioId>0){loadPodcastPrograms(currentPodcastRadioId,currentPodcastName,"");return;}
        long id=currentSongId(); if(id<=0)return;
        playbackState.setText("正在加载专辑页面…");
        io.execute(()->{try{
            JSONObject detail=get(apiBase+"/song/detail?ids="+id);
            JSONArray songs=detail.optJSONArray("songs"); JSONObject song=songs==null?null:songs.optJSONObject(0);
            JSONObject al=song==null?null:song.optJSONObject("al");
            long albumId=al==null?0:al.optLong("id");
            if(albumId<=0)throw new IOException("album missing");
            JSONObject response=get(apiBase+"/album?id="+albumId);
            JSONObject album=response.optJSONObject("album");
            if(album==null)throw new IOException("album unavailable");
            JSONArray tracks=album.optJSONArray("songs");
            if(tracks==null||tracks.length()==0)tracks=response.optJSONArray("songs");
            if(tracks==null||tracks.length()==0)tracks=fetchAlbumTracks(albumId);
            final JSONArray albumTracks=tracks;
            String name=album.optString("name","专辑");
            runOnUiThread(()->showEmbeddedMusicPage(name,"专辑",albumTracks));
        }catch(Exception e){runOnUiThread(()->playbackState.setText("专辑页面暂不可用"));}});
    }
    void navigateEmbeddedBack(){
        if(!embeddedBackStack.isEmpty()){
            Runnable previous=embeddedBackStack.remove(embeddedBackStack.size()-1);
            previous.run();
        }else{
            enterImmersivePlayback();
        }
    }
    void showEmbeddedMusicPage(String name,String kind,JSONArray tracks){
        immersivePlayback=false;
        embeddedContentPage=true;
        if(playbackNow!=null)playbackNow.setVisibility(View.GONE);
        if(title!=null)title.setVisibility(View.GONE);
        if(artist!=null)artist.setVisibility(View.GONE);
        if(albumInfo!=null)albumInfo.setVisibility(View.GONE);
        if(playbackState!=null)playbackState.setVisibility(View.GONE);
        if(playbackTopSpacer!=null)playbackTopSpacer.setVisibility(View.GONE);
        if(playbackMetadataSpacer!=null)playbackMetadataSpacer.setVisibility(View.GONE);
        if(playbackBottomSpacer!=null)playbackBottomSpacer.setVisibility(View.GONE);
        if(playbackSpacer!=null)playbackSpacer.setVisibility(View.GONE);
        if(playbackProgress!=null)playbackProgress.setVisibility(View.VISIBLE);
        if(playbackControls!=null)playbackControls.setVisibility(View.VISIBLE);
        if(loginPanel!=null)loginPanel.setVisibility(View.GONE);
        if(appPanel!=null)appPanel.setVisibility(View.VISIBLE);
        if(coverFrame!=null)coverFrame.setVisibility(View.VISIBLE);
        playlistHeading.setText(name);
        results.removeAllViews();
        TextView back=actionText("‹ 返回");
        LinearLayout.LayoutParams backLp=new LinearLayout.LayoutParams(-2,dp(34)); backLp.bottomMargin=dp(8);
        results.addView(back,backLp);
        back.setOnClickListener(v->navigateEmbeddedBack());
        TextView subtitle=label(kind+" · "+(tracks==null?0:tracks.length())+" 首歌曲",12,0xff99948b);
        results.addView(subtitle,new LinearLayout.LayoutParams(-1,dp(30)));
        if(tracks==null||tracks.length()==0){
            results.addView(label("暂无可显示的歌曲",14,0xff777777));
            return;
        }
        if("专辑".equals(kind)){
            TextView playAll=actionText("▶  播放全部");
            LinearLayout.LayoutParams playAllLp=new LinearLayout.LayoutParams(-2,dp(36));
            playAllLp.bottomMargin=dp(8);
            results.addView(playAll,playAllLp);
            playAll.setOnClickListener(v->showAlbumPlayOptions(tracks,name));
        }
        int visibleTrackCount="歌手".equals(kind)?Math.min(8,tracks.length()):tracks.length();
        for(int i=0;i<visibleTrackCount;i++){
            JSONObject song=tracks.optJSONObject(i); if(song==null)continue;
            final int index=i;
            String songName=song.optString("name","未知歌曲");
            JSONArray ar=song.optJSONArray("ar"); if(ar==null)ar=song.optJSONArray("artists");
            String singers="";
            if(ar!=null)for(int j=0;j<ar.length();j++){JSONObject one=ar.optJSONObject(j);if(one!=null){if(!singers.isEmpty())singers+=" / ";singers+=one.optString("name","");}}
            LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.VERTICAL); row.setPadding(dp(8),dp(8),dp(6),dp(8));
            TextView songTitle=label(songName,14,0xff20334b); row.addView(songTitle);
            TextView songArtist=label(singers,11,0xff99948b); row.addView(songArtist);
            row.setFocusable(true);row.setClickable(true);applyTvFocus(row,false);
            row.setOnClickListener(v->setSearchQueue(tracks,index));
            results.addView(row,new LinearLayout.LayoutParams(-1,-2));
            View line=new View(this);line.setBackgroundColor(0xffeee9e1);results.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
        }
        results.post(()->{animatePageTransition(results);if(results.getChildCount()>1)results.getChildAt(1).requestFocus();});
    }
    void showAlbumPlayOptions(JSONArray tracks,String albumName){
        new android.app.AlertDialog.Builder(this).setTitle("播放专辑")
            .setItems(new String[]{"替换当前播放列表","插入到下一首播放"},(dialog,which)->{
                java.util.ArrayList<Long> ids=new java.util.ArrayList<>();
                java.util.ArrayList<String> names=new java.util.ArrayList<>();
                java.util.ArrayList<String> singers=new java.util.ArrayList<>();
                java.util.ArrayList<String> arts=new java.util.ArrayList<>();
                for(int i=0;i<tracks.length();i++){
                    JSONObject song=tracks.optJSONObject(i);if(song==null)continue;
                    long id=song.optLong("id");if(id<=0)continue;
                    String songName=song.optString("name","未知歌曲");
                    JSONArray ar=song.optJSONArray("ar");if(ar==null)ar=song.optJSONArray("artists");
                    String singer="";
                    if(ar!=null)for(int j=0;j<ar.length();j++){
                        JSONObject a=ar.optJSONObject(j);
                        if(a!=null){if(!singer.isEmpty())singer+=" / ";singer+=a.optString("name","");}
                    }
                    JSONObject al=song.optJSONObject("al");if(al==null)al=song.optJSONObject("album");
                    String art=al==null?"":al.optString("picUrl",al.optString("blurPicUrl",""));
                    ids.add(id);names.add(songName);singers.add(singer);arts.add(art);
                }
                if(ids.isEmpty()){playbackState.setText("这张专辑没有可播放的歌曲");return;}
                if(which==0){
                    queueIds.clear();queueNames.clear();queueArtists.clear();queueArts.clear();
                    queueIds.addAll(ids);queueNames.addAll(names);queueArtists.addAll(singers);queueArts.addAll(arts);
                    queueIndex=0;
                    playSong(queueIds.get(0),queueNames.get(0),queueArtists.get(0),queueArts.get(0));
                    playbackState.setText("已用《"+albumName+"》替换播放列表");
                }else if(queueIds.isEmpty() || queueIndex<0 || queueIndex>=queueIds.size()){
                    queueIds.clear();queueNames.clear();queueArtists.clear();queueArts.clear();
                    queueIds.addAll(ids);queueNames.addAll(names);queueArtists.addAll(singers);queueArts.addAll(arts);
                    queueIndex=0;
                    playSong(queueIds.get(0),queueNames.get(0),queueArtists.get(0),queueArts.get(0));
                }else{
                    int insertAt=Math.min(queueIndex+1,queueIds.size());
                    queueIds.addAll(insertAt,ids);queueNames.addAll(insertAt,names);
                    queueArtists.addAll(insertAt,singers);queueArts.addAll(insertAt,arts);
                    playbackState.setText("《"+albumName+"》已插入下一首，当前播放结束后开始");
                }
            }).setNegativeButton("取消",null).show();
    }
    void showCurrentAlbum(){
        long id=currentSongId();if(id<=0){playbackState.setText("请先播放一首歌曲");return;}
        playbackState.setText("正在读取专辑信息…");
        io.execute(()->{try{
            JSONObject detail=get(apiBase+"/song/detail?ids="+id);
            JSONArray songs=detail.optJSONArray("songs");JSONObject song=songs==null?null:songs.optJSONObject(0);
            JSONObject album=song==null?null:song.optJSONObject("al");
            long albumId=album==null?0:album.optLong("id");
            if(albumId<=0)throw new Exception("album unavailable");
            JSONObject response=get(apiBase+"/album?id="+albumId);
            JSONObject data=response.optJSONObject("album");
            if(data==null)throw new Exception("album missing");
            StringBuilder body=new StringBuilder(data.optString("name","")).append("\\n");
            JSONObject artist=data.optJSONObject("artist");
            if(artist!=null)body.append("歌手：").append(artist.optString("name","")).append("\\n");
            body.append("发行时间：").append(data.optLong("publishTime")>0?new java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.getDefault()).format(new java.util.Date(data.optLong("publishTime"))):"未知").append("\\n");
            body.append("简介：").append(data.optString("description","暂无简介"));
            JSONArray tracks=data.optJSONArray("songs");
            final JSONArray list=tracks;
            runOnUiThread(()->{
                android.app.AlertDialog.Builder dialog=new android.app.AlertDialog.Builder(this).setTitle("专辑信息").setMessage(body.toString()).setPositiveButton("关闭",null);
                if(list!=null&&list.length()>0)dialog.setNeutralButton("播放专辑曲目",(x,y)->playAlbumTracks(list));
                dialog.show();
            });
        }catch(Exception e){runOnUiThread(()->playbackState.setText("专辑信息暂不可用"));}});
    }
    void playAlbumTracks(JSONArray tracks){
        queueIds.clear();queueNames.clear();queueArtists.clear();queueArts.clear();
        for(int i=0;i<tracks.length();i++){
            JSONObject song=tracks.optJSONObject(i);if(song==null)continue;
            long id=song.optLong("id");if(id<=0)continue;
            queueIds.add(id);queueNames.add(song.optString("name","歌曲"));
            JSONArray ar=song.optJSONArray("ar");String artist="";
            if(ar!=null)for(int j=0;j<ar.length();j++){JSONObject a=ar.optJSONObject(j);if(a!=null){if(!artist.isEmpty())artist+=" / ";artist+=a.optString("name","");}}
            queueArtists.add(artist);JSONObject al=song.optJSONObject("al");queueArts.add(al==null?"":al.optString("picUrl",""));
        }
        if(!queueIds.isEmpty()){queueIndex=0;playQueueStep(0);}
    }
    void startHeartMode(){
        final int modeToken=++modeRequestToken;
        if(heartModeEnabled){
            heartModeEnabled=false;
            playbackModeIndex=0;
            shuffleEnabled=false;
            if(heartTrackView!=null)setFavoriteIcon(false);
            updatePlaybackModeControl();
            if(playbackState!=null)playbackState.setText("已退出心动模式");
            return;
        }
        long seed=currentSongId();
        if(seed<=0){playbackModeIndex=0;updatePlaybackModeControl();if(playbackState!=null)playbackState.setText("请先播放一首歌曲，再开启心动模式");return;}
        if(currentPlaylistId<=0){playbackModeIndex=0;updatePlaybackModeControl();if(playbackState!=null)playbackState.setText("心动模式需要从一个网易云歌单中播放歌曲，请先打开歌单");return;}
        heartModeEnabled=true;
        playbackModeIndex=4;
        updatePlaybackModeControl();
        if(heartTrackView!=null)setFavoriteIcon(false);
        shuffleEnabled=false;
        shufflePlayedIds.clear();
        playbackState.setText("正在生成网易云心动歌单…");
        io.execute(()->{
            try{
                JSONObject response=get(apiBase+"/playmode/intelligence/list?id="+seed+"&pid="+currentPlaylistId+"&sid="+seed+"&count=30");
                JSONArray songs=response.optJSONArray("data");
                if(songs==null)songs=response.optJSONArray("songs");
                if(songs==null){JSONObject data=response.optJSONObject("data");if(data!=null){songs=data.optJSONArray("songs");if(songs==null)songs=data.optJSONArray("playlist");if(songs==null)songs=data.optJSONArray("dailySongs");}}
                final JSONArray result=songs;
                runOnUiThread(()->{
                    if(modeToken!=modeRequestToken||!heartModeEnabled)return;
                    if(result==null||result.length()==0){heartModeEnabled=false;playbackModeIndex=0;updatePlaybackModeControl();if(heartTrackView!=null)setFavoriteIcon(false);playbackState.setText("网易云暂未返回心动推荐，可能是接口或歌单权限限制");return;}
                    setSearchQueue(result,0);
                    playbackState.setText("网易云心动模式已开启 · "+result.length()+" 首推荐");
                });
            }catch(Exception e){runOnUiThread(()->{if(modeToken!=modeRequestToken)return;heartModeEnabled=false;playbackModeIndex=0;updatePlaybackModeControl();if(heartTrackView!=null)setFavoriteIcon(false);playbackState.setText("心动模式暂不可用："+exceptionSummary(e));});}
        });
    }
    void loadMoreHeartModeSongs(){
        if(!heartModeEnabled||currentSongId()<=0||currentPlaylistId<=0)return;
        final int modeToken=modeRequestToken;
        long seed=currentSongId();
        io.execute(()->{
            try{
                JSONObject response=get(apiBase+"/playmode/intelligence/list?id="+seed+"&pid="+currentPlaylistId+"&sid="+seed+"&count=30");
                JSONArray songs=response.optJSONArray("data");
                if(songs==null)songs=response.optJSONArray("songs");
                if(songs==null){JSONObject data=response.optJSONObject("data");if(data!=null){songs=data.optJSONArray("songs");if(songs==null)songs=data.optJSONArray("playlist");if(songs==null)songs=data.optJSONArray("dailySongs");}}
                final JSONArray result=songs;
                runOnUiThread(()->{
                    if(modeToken!=modeRequestToken||!heartModeEnabled)return;
                    if(result==null||result.length()==0){heartModeEnabled=false;if(heartTrackView!=null)setFavoriteIcon(false);playbackState.setText("心动推荐已播放完毕");return;}
                    setSearchQueue(result,0);
                    playbackState.setText("心动模式 · 已更新下一组推荐");
                });
            }catch(Exception e){runOnUiThread(()->{if(modeToken!=modeRequestToken)return;heartModeEnabled=false;if(heartTrackView!=null)setFavoriteIcon(false);playbackState.setText("心动推荐暂时中断");});}
        });
    }
    void handleSimilarRoamButton(){
        if(!similarRoamEnabled){startSimilarRoam(true);return;}
        showRoamChoiceDialog();
    }
    void savePreRoamQueue(){
        roamSavedIds.clear();roamSavedIds.addAll(queueIds);
        roamSavedNames.clear();roamSavedNames.addAll(queueNames);
        roamSavedArtists.clear();roamSavedArtists.addAll(queueArtists);
        roamSavedArts.clear();roamSavedArts.addAll(queueArts);
        roamSavedIndex=queueIndex;roamSavedSongId=currentSongId;
    }
    void showRoamChoiceDialog(){
        final android.app.Dialog dialog=new android.app.Dialog(this);
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12),dp(10),dp(12),dp(9));panel.setBackground(bg(0xfffbfaf7,14));
        TextView heading=label("相似歌曲漫游",17,0xff20334b);heading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        panel.addView(heading,new LinearLayout.LayoutParams(-1,dp(32)));
        TextView hint=label("你想如何继续？",12,0xff8e887f);panel.addView(hint,new LinearLayout.LayoutParams(-1,dp(26)));
        TextView restart=label("✧  以当前歌曲重新漫游",14,0xffc78354);
        TextView stop=label("■  关闭漫游，返回之前的歌曲",14,0xff20334b);
        TextView cancel=label("暂不操作",12,0xff99948b);
        for(TextView action:new TextView[]{restart,stop,cancel}){action.setGravity(Gravity.CENTER_VERTICAL);action.setPadding(dp(10),0,dp(10),0);action.setFocusable(true);action.setClickable(true);action.setBackground(bg(0xfff3eee7,10));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(42));lp.topMargin=dp(6);panel.addView(action,lp);applyTvFocus(action,false);}
        restart.setOnClickListener(v->{dialog.dismiss();startSimilarRoam(false);});
        stop.setOnClickListener(v->{dialog.dismiss();stopSimilarRoamAndRestore();});
        cancel.setOnClickListener(v->dialog.dismiss());
        dialog.setContentView(panel);dialog.setOnShowListener(x->{android.view.Window w=dialog.getWindow();if(w!=null){w.setBackgroundDrawableResource(android.R.color.transparent);w.setLayout(dp(280),-2);w.setGravity(Gravity.CENTER);}});
        dialog.show();if(dialog.getWindow()!=null){dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);dialog.getWindow().setLayout(dp(280),-2);}restart.requestFocus();
    }
    void startSimilarRoam(boolean saveOriginal){
        final int modeToken=++modeRequestToken;
        long seed=currentSongId();if(seed<=0){playbackState.setText("请先播放一首歌曲，再开始相似歌曲漫游");return;}
        if(saveOriginal)savePreRoamQueue();
        similarRoamEnabled=true;heartModeEnabled=false;shuffleEnabled=false;repeatMode=Player.REPEAT_MODE_OFF;
        if(player!=null)player.setRepeatMode(Player.REPEAT_MODE_OFF);
        if(similarRoamView!=null){setRoamIcon();similarRoamView.setContentDescription("漫游已开启，再按可重新选择起点或关闭");}
        if(roamStatusView!=null)roamStatusView.setVisibility(View.VISIBLE);
        if(heartTrackView!=null)setFavoriteIcon(false);playbackState.setText("正在寻找相似歌曲…");fetchSimilarRoamBatch(seed,true,modeToken);
    }
    void stopSimilarRoamAndRestore(){
        modeRequestToken++;
        similarRoamEnabled=false;if(similarRoamView!=null){setRoamIcon();similarRoamView.setContentDescription("开始相似歌曲漫游");}
        if(roamStatusView!=null)roamStatusView.setVisibility(View.GONE);
        queueIds.clear();queueIds.addAll(roamSavedIds);queueNames.clear();queueNames.addAll(roamSavedNames);queueArtists.clear();queueArtists.addAll(roamSavedArtists);queueArts.clear();queueArts.addAll(roamSavedArts);
        queueIndex=roamSavedIndex;int pos=queueIds.indexOf(roamSavedSongId);if(pos>=0)queueIndex=pos;
        if(queueIndex>=0&&queueIndex<queueIds.size())playSong(queueIds.get(queueIndex),queueNames.get(queueIndex),queueArtists.get(queueIndex),queueArts.get(queueIndex));else playbackState.setText("漫游已关闭");
    }
    void fetchSimilarRoamBatch(long seed,boolean firstBatch,int modeToken){
        io.execute(()->{try{JSONObject response=get(apiBase+"/simi/song?id="+seed+"&limit=30");JSONArray songs=response.optJSONArray("songs");if(songs==null||songs.length()==0)throw new Exception("no similar songs");runOnUiThread(()->{if(modeToken!=modeRequestToken||!similarRoamEnabled)return;setSearchQueue(songs,0);playbackState.setText(firstBatch?"相似歌曲漫游已开始":"漫游已为你接上下一组相似歌曲");});}
        catch(Exception e){runOnUiThread(()->{if(modeToken!=modeRequestToken)return;similarRoamEnabled=false;if(similarRoamView!=null)setRoamIcon();playbackState.setText("相似歌曲漫游暂不可用："+exceptionSummary(e));});}});
    }
    void loadMoreSimilarRoamSongs(){if(!similarRoamEnabled)return;long seed=currentSongId();if(seed<=0){similarRoamEnabled=false;return;}playbackState.setText("正在继续探索相似歌曲…");fetchSimilarRoamBatch(seed,false,modeRequestToken);}
    void playSimilarSongs(){startSimilarRoam(true);}
    void refreshFavoriteState(long songId){
        if(accountUid<=0||songId<=0)return;
        io.execute(()->{try{
            JSONObject response=get(apiBase+"/likelist?uid="+accountUid);
            JSONArray ids=response.optJSONArray("ids");if(ids==null)ids=response.optJSONArray("data");
            boolean liked=false;
            if(ids!=null)for(int i=0;i<ids.length();i++){Object value=ids.opt(i);long found=value instanceof JSONObject?((JSONObject)value).optLong("id"):ids.optLong(i);if(found==songId){liked=true;break;}}
            final boolean state=liked;
            runOnUiThread(()->{if(currentSongId==songId){currentSongFavorited=state;if(heartTrackView!=null){setFavoriteIcon(state);heartTrackView.setContentDescription(state?"已收藏，点击取消收藏":"未收藏，点击收藏");}}});
        }catch(Exception ignored){}});
    }
    void toggleFavoriteCurrentSong(){
        long id=currentSongId();if(id<=0||favoriteRequestPending){playbackState.setText("请先播放一首歌曲");return;}
        favoriteRequestPending=true;boolean target=!currentSongFavorited;
        io.execute(()->{try{
            JSONObject result=get(apiBase+"/like?id="+id+"&like="+(target?"true":"false"));
            boolean ok=result.optInt("code",0)==200;
            runOnUiThread(()->{favoriteRequestPending=false;if(ok){currentSongFavorited=target;if(heartTrackView!=null){setFavoriteIcon(target);heartTrackView.setContentDescription(target?"已收藏，点击取消收藏":"未收藏，点击收藏");}playbackState.setText(target?"已收藏到我喜欢的":"已从我喜欢的移除");}else playbackState.setText("收藏操作失败："+result.optString("message","网易云未接受请求"));});
        }catch(Exception e){runOnUiThread(()->{favoriteRequestPending=false;playbackState.setText("收藏操作失败："+exceptionSummary(e));});}});
    }
    void showCurrentLyrics() {
        long id=queueIndex>=0&&queueIndex<queueIds.size()?queueIds.get(queueIndex):0;
        if(id<=0){playbackState.setText("请先播放一首歌曲");return;}
        playbackState.setText("正在获取歌词…");
        io.execute(()->{
            try {
                JSONObject response=get(apiBase+"/lyric?id="+id);
                JSONObject l=response.optJSONObject("lrc");
                String raw=l==null?"":l.optString("lyric","");
                final String lyric=raw;
                runOnUiThread(()->{
                    lyricTimes.clear(); lyricLines.clear();
                    java.util.regex.Pattern pattern=java.util.regex.Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?\\](.*)");
                    for(String line:lyric.split("\\n")){
                        java.util.regex.Matcher m=pattern.matcher(line);
                        while(m.find()){
                            long ms=(Long.parseLong(m.group(1))*60+Long.parseLong(m.group(2)))*1000;
                            if(m.group(3)!=null){String frac=m.group(3);ms+=Long.parseLong(frac)*(frac.length()==1?100:frac.length()==2?10:1);}
                            lyricTimes.add(ms);lyricLines.add(m.group(4).trim());
                        }
                    }
                    if(lyricLines.isEmpty()){lyricLines.add(lyric.isEmpty()?"暂无可用歌词":lyric);lyricTimes.add(0L);}
                    android.widget.ScrollView scroll=new android.widget.ScrollView(this);
                    lyricDisplay=new TextView(this);lyricDisplay.setTextSize(20);lyricDisplay.setTextColor(0xff20334b);
                    lyricDisplay.setGravity(Gravity.CENTER);lyricDisplay.setPadding(dp(18),dp(18),dp(18),dp(18));
                    scroll.addView(lyricDisplay);
                    android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle("逐句同步歌词").setView(scroll).setPositiveButton("关闭",null).create();
                    dialog.setOnDismissListener(x->lyricHandler.removeCallbacks(lyricTicker));
                    dialog.show(); updateSyncedLyric(); lyricHandler.removeCallbacks(lyricTicker);lyricHandler.post(lyricTicker);
                });
            }catch(Exception e){runOnUiThread(()->playbackState.setText("歌词暂不可用"));}
        });
    }
    void updateSyncedLyric(){
        if(lyricDisplay==null||lyricLines.isEmpty())return;
        long pos=player==null?0:Math.max(0,player.getCurrentPosition());
        int active=0;
        for(int i=0;i<lyricTimes.size();i++){if(lyricTimes.get(i)<=pos)active=i;else break;}
        StringBuilder text=new StringBuilder();
        for(int i=Math.max(0,active-2);i<Math.min(lyricLines.size(),active+4);i++){
            if(i==active)text.append("▶  ").append(lyricLines.get(i)).append("\\n\\n");
            else text.append(lyricLines.get(i)).append("\\n\\n");
        }
        lyricDisplay.setText(text.toString());
    }
    void postCurrentComment(){
        long id=queueIndex>=0&&queueIndex<queueIds.size()?queueIds.get(queueIndex):0;
        if(id<=0){playbackState.setText("请先播放一首歌曲");return;}
        EditText input=new EditText(this);input.setMinLines(2);input.setHint("写下你的评论");
        new android.app.AlertDialog.Builder(this).setTitle("发表评论").setView(input)
            .setPositiveButton("发送",(d,w)->{
                String content=input.getText().toString().trim();if(content.isEmpty())return;
                playbackState.setText("正在发送评论…");
                io.execute(()->{try{
                    JSONObject result=get(apiBase+"/comment?t=1&type=0&id="+id+"&content="+URLEncoder.encode(content,"UTF-8"));
                    boolean ok=result.optInt("code",0)==200;
                    runOnUiThread(()->playbackState.setText(ok?"评论已提交":"评论未发送："+result.optString("message","接口拒绝")));
                }catch(Exception e){runOnUiThread(()->playbackState.setText("发表评论失败"));}
                });
            }).setNegativeButton("取消",null).show();
    }
    void showCurrentComments() {
        long id=queueIndex>=0&&queueIndex<queueIds.size()?queueIds.get(queueIndex):0;
        if(id<=0){playbackState.setText("请先播放一首歌曲");return;}
        playbackState.setText("正在加载评论…");
        io.execute(()->{
            try {
                JSONObject response=get(apiBase+"/comment/music?id="+id+"&limit=40");
                JSONArray hot=response.optJSONArray("hotComments");
                JSONArray latest=response.optJSONArray("comments");
                if(latest==null)latest=hot;
                final JSONArray hotList=hot, latestList=latest;
                final int total=response.optInt("total",latestList==null?0:latestList.length());
                runOnUiThread(()->showCommentsDialog(id,hotList,latestList,total,false));
            } catch(Exception e){runOnUiThread(()->playbackState.setText("评论暂不可用"));}
        });
    }
    private void showCommentsDialog(long songId,JSONArray hot,JSONArray latest,int total,boolean showLatest){
        JSONArray data=showLatest?latest:((hot!=null&&hot.length()>0)?hot:latest);
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22),dp(18),dp(22),dp(16));page.setBackground(bg(0xfff8f6f1,14));
        LinearLayout heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleGroup=new LinearLayout(this);titleGroup.setOrientation(LinearLayout.VERTICAL);
        TextView headingTitle=label("歌曲评论",21,0xff27364a);headingTitle.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        titleGroup.addView(headingTitle);
        String songName=queueIndex>=0&&queueIndex<queueNames.size()?queueNames.get(queueIndex):"正在播放";
        String songArtist=queueIndex>=0&&queueIndex<queueArtists.size()?queueArtists.get(queueIndex):"";
        TextView songLine=label(songName+(songArtist.isEmpty()?"":"  ·  "+songArtist),12,0xff898781);
        songLine.setSingleLine(true);songLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams songLp=new LinearLayout.LayoutParams(-1,-2);songLp.topMargin=dp(4);titleGroup.addView(songLine,songLp);
        heading.addView(titleGroup,new LinearLayout.LayoutParams(0,-2,1));
        TextView count=label(total+" 条评论",12,0xffc78354);count.setGravity(Gravity.CENTER);
        heading.addView(count,new LinearLayout.LayoutParams(-2,-2));
        page.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout tabs=new LinearLayout(this);tabs.setGravity(Gravity.CENTER_VERTICAL);
        TextView hotTab=actionText("热门评论");TextView latestTab=actionText("最新评论");
        for(TextView tab:new TextView[]{hotTab,latestTab}){tab.setGravity(Gravity.CENTER);tab.setFocusable(true);tab.setPadding(dp(12),0,dp(12),0);tabs.addView(tab,new LinearLayout.LayoutParams(-2,dp(38)));}
        hotTab.setTextColor(showLatest?0xff8e887f:0xffc78354);latestTab.setTextColor(showLatest?0xffc78354:0xff8e887f);
        LinearLayout.LayoutParams tabsLp=new LinearLayout.LayoutParams(-1,dp(38));tabsLp.topMargin=dp(10);page.addView(tabs,tabsLp);
        View divider=new View(this);divider.setBackgroundColor(0xffe7e2d9);page.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        if(data==null||data.length()==0){
            TextView empty=label("还没有评论，来发表第一条评论吧。",14,0xff898781);empty.setGravity(Gravity.CENTER);
            empty.setPadding(0,dp(38),0,dp(38));list.addView(empty,new LinearLayout.LayoutParams(-1,-2));
        }else{
            for(int i=0;i<data.length();i++){
                JSONObject c=data.optJSONObject(i);if(c==null)continue;
                JSONObject user=c.optJSONObject("user");if(user==null)user=new JSONObject();
                String nickname=user.optString("nickname","网易云用户");
                String content=c.optString("content","");
                JSONObject liked=c.optJSONObject("liked");
                int likedCount=c.optInt("likedCount",0);
                int replyCount=c.optInt("replyCount",0);
                LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(13),dp(12),dp(13),dp(12));card.setBackground(bg(0xffffffff,10));
                LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
                String avatarUrl=user.optString("avatarUrl",user.optString("avatar",""));
                ImageView avatar=new ImageView(this);avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
                android.graphics.drawable.GradientDrawable avatarShape=new android.graphics.drawable.GradientDrawable();
                avatarShape.setShape(android.graphics.drawable.GradientDrawable.OVAL);avatarShape.setColor(0xffffe8d8);
                avatar.setBackground(avatarShape);avatar.setClipToOutline(true);
                avatar.setContentDescription(nickname+"的头像");
                LinearLayout.LayoutParams avatarLp=new LinearLayout.LayoutParams(dp(38),dp(38));
                row.addView(avatar,avatarLp);
                if(avatarUrl.startsWith("http"))loadSmallArtwork(avatarUrl,avatar);
                else {avatar.setImageDrawable(null);avatar.setBackground(avatarShape);}
                TextView name=label(nickname,13,0xff344052);name.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
                LinearLayout.LayoutParams nameLp=new LinearLayout.LayoutParams(0,-2,1);nameLp.leftMargin=dp(10);row.addView(name,nameLp);
                TextView likes=label("♡  "+likedCount,12,0xff9a948a);likes.setGravity(Gravity.CENTER_VERTICAL);row.addView(likes);
                card.addView(row);
                TextView message=label(content,14,0xff343a43);message.setGravity(Gravity.TOP|Gravity.LEFT);
                message.setLineSpacing(dp(2),1f);
                LinearLayout.LayoutParams msgLp=new LinearLayout.LayoutParams(-1,-2);msgLp.leftMargin=dp(44);msgLp.topMargin=dp(8);card.addView(message,msgLp);
                if(replyCount>0){TextView replies=label(replyCount+" 条回复",11,0xffc78354);LinearLayout.LayoutParams replyLp=new LinearLayout.LayoutParams(-1,-2);replyLp.leftMargin=dp(44);replyLp.topMargin=dp(7);card.addView(replies,replyLp);}
                LinearLayout.LayoutParams cardLp=new LinearLayout.LayoutParams(-1,-2);cardLp.topMargin=dp(9);list.addView(card,cardLp);
            }
        }
        scroll.addView(list);LinearLayout.LayoutParams scrollLp=new LinearLayout.LayoutParams(-1,0,1);scrollLp.topMargin=dp(4);page.addView(scroll,scrollLp);
        LinearLayout footer=new LinearLayout(this);footer.setGravity(Gravity.CENTER_VERTICAL);
        TextView write=actionText("写评论");write.setGravity(Gravity.CENTER);write.setBackground(bg(0xffffe8d8,9));
        footer.addView(write,new LinearLayout.LayoutParams(0,dp(40),1));
        TextView close=actionText("关闭");close.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams closeLp=new LinearLayout.LayoutParams(dp(90),dp(40));closeLp.leftMargin=dp(10);footer.addView(close,closeLp);
        LinearLayout.LayoutParams footerLp=new LinearLayout.LayoutParams(-1,-2);footerLp.topMargin=dp(12);page.addView(footer,footerLp);
        android.app.Dialog dialog=new android.app.Dialog(this);dialog.setContentView(page);
        android.view.Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawableResource(android.R.color.transparent);window.setLayout((int)(getResources().getDisplayMetrics().widthPixels*.78f),(int)(getResources().getDisplayMetrics().heightPixels*.82f));}
        hotTab.setOnClickListener(v->{dialog.dismiss();showCommentsDialog(songId,hot,latest,total,false);});
        latestTab.setOnClickListener(v->{dialog.dismiss();showCommentsDialog(songId,hot,latest,total,true);});
        write.setOnClickListener(v->{dialog.dismiss();postCurrentComment();});
        close.setOnClickListener(v->dialog.dismiss());
        dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().setLayout((int)(getResources().getDisplayMetrics().widthPixels*.78f),(int)(getResources().getDisplayMetrics().heightPixels*.82f));
    }
    void toggleLikeCurrent(){
        long id=queueIndex>=0&&queueIndex<queueIds.size()?queueIds.get(queueIndex):0;
        if(id<=0||accountUid<=0){playbackState.setText("请先登录并播放歌曲");return;}
        playbackState.setText("正在同步喜欢状态…");
        io.execute(()->{
            try{
                JSONObject liked=get(apiBase+"/likelist?uid="+accountUid);
                JSONArray songs=liked.optJSONArray("ids");
                if(songs==null)songs=liked.optJSONArray("songs");
                boolean already=false;
                if(songs!=null)for(int i=0;i<songs.length();i++){
                    Object v=songs.opt(i);
                    if(v instanceof Number && ((Number)v).longValue()==id){already=true;break;}
                    if(v instanceof JSONObject && ((JSONObject)v).optLong("id")==id){already=true;break;}
                }
                boolean target=!already;
                JSONObject result=get(apiBase+"/like?id="+id+"&like="+target);
                boolean ok=result.optInt("code",0)==200;
                final String message=ok?(target?"已加入我喜欢":"已取消喜欢"):"收藏同步失败："+result.optString("message","接口未确认");
                runOnUiThread(()->playbackState.setText(message));
            }catch(Exception e){runOnUiThread(()->playbackState.setText("收藏同步失败：请检查登录状态"));}
        });
    }
    void enterImmersivePlayback() {
        if(left!=null&&left.getBackground()!=null&&left.getBackground().getConstantState()!=null)homeLeftBackground=left.getBackground().getConstantState().newDrawable().mutate();
        if(right!=null&&right.getBackground()!=null&&right.getBackground().getConstantState()!=null)homeRightBackground=right.getBackground().getConstantState().newDrawable().mutate();
        immersivePlayback = true;
        embeddedContentPage=false;
        applyPlaybackSkin(getSharedPreferences("minimal_settings",MODE_PRIVATE).getInt("playback_skin",0));
        if(loginPanel!=null) loginPanel.setVisibility(View.GONE);
        if(appPanel!=null) appPanel.setVisibility(View.GONE);
        if(playbackNow!=null) playbackNow.setVisibility(View.VISIBLE);
        if(title!=null) title.setVisibility(View.VISIBLE);
        if(artist!=null) artist.setVisibility(View.VISIBLE);
        if(albumInfo!=null) albumInfo.setVisibility(View.VISIBLE);
        if(playbackProgress!=null) playbackProgress.setVisibility(View.VISIBLE);
        if(playbackControls!=null) playbackControls.setVisibility(View.VISIBLE);
        if(playbackTransport!=null) playbackTransport.setVisibility(View.VISIBLE);
        if(playbackTopSpacer!=null) playbackTopSpacer.setVisibility(View.GONE);
        if(playbackMetadataSpacer!=null) playbackMetadataSpacer.setVisibility(View.VISIBLE);
        if(playbackBottomSpacer!=null) playbackBottomSpacer.setVisibility(View.VISIBLE);
        if(playbackSpacer!=null) playbackSpacer.setVisibility(View.GONE);
        if(playbackState!=null) playbackState.setVisibility(View.GONE);
        if(right!=null) right.setFocusable(false);
        getWindow().getDecorView().setSystemUiVisibility(5894 | 1024 | 512);
        animatePageTransition(right);
    }
    void leaveImmersivePlayback() {
        immersivePlayback = false;
        embeddedContentPage=false;
        if(queuePanel!=null){((android.view.ViewGroup)getWindow().getDecorView()).removeView(queuePanel);queuePanel=null;}
        if(left!=null){if(homeLeftBackground!=null)left.setBackground(homeLeftBackground);left.setBackgroundColor(panelColor);}
        if(right!=null&&homeRightBackground!=null)right.setBackground(homeRightBackground);
        if(title!=null)title.setTextColor(0xff20334b);
        if(artist!=null)artist.setTextColor(0xffc78354);
        if(playbackNow!=null)playbackNow.setTextColor(0xffc78354);
        if(playbackStereo!=null)playbackStereo.setTextColor(0xff6f7077);
        if(playbackElapsed!=null)playbackElapsed.setTextColor(0xff6f7077);
        if(playbackDuration!=null)playbackDuration.setTextColor(0xff6f7077);
        heartModeEnabled=false;
        if(heartTrackView!=null)setFavoriteIcon(false);
        if(similarRoamEnabled){similarRoamEnabled=false;if(similarRoamView!=null)setRoamIcon();}
        if(playbackNow!=null) playbackNow.setVisibility(View.GONE);
        if(title!=null) title.setVisibility(View.GONE);
        if(artist!=null) artist.setVisibility(View.GONE);
        if(albumInfo!=null) albumInfo.setVisibility(View.GONE);
        if(playbackState!=null) playbackState.setVisibility(View.GONE);
        if(playbackProgress!=null) playbackProgress.setVisibility(View.VISIBLE);
        if(appPanel!=null && loginPanel!=null && loginPanel.getVisibility()==View.GONE) appPanel.setVisibility(View.VISIBLE);
        if(playbackControls!=null) playbackControls.setVisibility(View.VISIBLE);
        if(playbackTransport!=null) playbackTransport.setVisibility(View.VISIBLE);
        if(playbackTopSpacer!=null) playbackTopSpacer.setVisibility(View.GONE);
        // This weighted spacer must be hidden when returning to the home/library layout.
        if(playbackMetadataSpacer!=null) playbackMetadataSpacer.setVisibility(View.GONE);
        if(playbackBottomSpacer!=null) playbackBottomSpacer.setVisibility(View.GONE);
        if(playbackSpacer!=null) playbackSpacer.setVisibility(View.GONE);
        if(right!=null) right.setFocusable(true);
        if(results!=null && results.getChildCount()>0) results.getChildAt(0).requestFocus();
        else if(searchInput!=null) searchInput.requestFocus();
        animatePageTransition(right);
    }
    @Override public void onBackPressed() {
        if(queuePanel!=null){((android.view.ViewGroup)getWindow().getDecorView()).removeView(queuePanel);queuePanel=null;return;}
        if(embeddedContentPage) { navigateEmbeddedBack(); return; }
        if(immersivePlayback) { leaveImmersivePlayback(); return; }
        if(currentPlaylistId>0) { loadLibrary(currentLibraryLabel,currentLibraryEndpoint); return; }
        if(appPanel!=null && appPanel.getVisibility()==View.VISIBLE) { showFeatureMenu(); return; }
        super.onBackPressed();
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if(immersivePlayback && event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0) {
            switch(event.getKeyCode()) {
                // Let DPAD and ENTER reach Android's focused-view navigation.
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    togglePlayback(); return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                    if(player!=null) player.play(); return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    if(player!=null) player.pause(); return true;
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_INFO:
                case KeyEvent.KEYCODE_GUIDE:
                    showQueue(); return true;
                case KeyEvent.KEYCODE_SETTINGS:
                    showPlaybackOptions(); return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
    void seekPlayback(long offsetMs){
        if(player==null || player.getDuration()<=0 || player.isCurrentMediaItemLive()) return;
        long duration=player.getDuration();
        long target=Math.max(0L,Math.min(duration,player.getCurrentPosition()+offsetMs));
        player.seekTo(target);
        if(playbackProgress!=null) playbackProgress.setProgress((int)(1000L*target/duration));
    }
    void togglePlayback(){if(player!=null){if(player.isPlaying())player.pause();else player.play();}}
    void showPlaybackOptions() {
        String repeat=repeatMode==Player.REPEAT_MODE_OFF?"循环关闭":repeatMode==Player.REPEAT_MODE_ALL?"列表循环":"单曲循环";
        String[] options={"上一首","下一首",player!=null&&player.isPlaying()?"暂停":"播放", "播放队列",repeat,"随机播放","心动模式","更多歌曲信息"};
        new android.app.AlertDialog.Builder(this).setTitle("播放选项").setItems(options,(dialog,which)->{
            switch(which) {
                case 0: playQueueStep(-1); break;
                case 1: playQueueStep(1); break;
                case 2: if(player!=null) { if(player.isPlaying()) player.pause(); else player.play(); } break;
                case 3: showQueue(); break;
                case 4: cycleRepeat(); break;
                case 5: toggleShuffle(); break;
                case 6: startHeartMode(); break;
                case 7: showSongMore(); break;
            }
        }).setNegativeButton("关闭",null).show();
    }
    void playSong(long id,String name,String singer,String artUrl) {
        if(id<=0) return;
        modeRequestToken++;
        currentSongId=id;
        refreshCurrentPlaybackMarkers();
        currentAlbumId=0;
        currentArtistId=0;
        int existing=queueIds.indexOf(id);
        if(existing>=0) queueIndex=existing;
        if(podcastQueueActive&&existing>=0&&existing<queuePodcastProgramIds.size()){
            currentIsPodcast=true;currentPodcastProgramId=queuePodcastProgramIds.get(existing);
        }else if(!podcastQueueActive){currentIsPodcast=false;currentPodcastProgramId=0;}
        else if(queueIds.isEmpty()){
            queueIds.add(id);queueNames.add(name);queueArtists.add(singer);queueArts.add(artUrl==null?"":artUrl);queueIndex=0;
        }
        currentSongFavorited=false;
        if(heartTrackView!=null)setFavoriteIcon(false);
        refreshFavoriteState(id);
        if(shuffleEnabled) shufflePlayedIds.add(id);
        final int requestToken=++playbackRequestToken;
        final int coverToken=++artworkRequestToken;
        // Keep the previous artwork visible until the next cover is ready to avoid a hard blank flash.
        // Load selected artwork in parallel with the playback URL request.
        if(artUrl!=null && artUrl.startsWith("http")) loadArtwork(artUrl);
        // Keep the existing playback status unchanged while a new track is resolving.
        final String displayName=name==null||name.trim().isEmpty()||"未知歌曲".equals(name)?"正在获取歌曲信息":name;
        if(title!=null){
            title.animate().cancel();
            title.animate().alpha(0.25f).setDuration(90L).withEndAction(()->{
                setPlaybackMixedText(title,displayName);
                fitTitleText(title,7,22);
                title.animate().alpha(1f).setDuration(190L).start();
            }).start();
        }
        if(artist!=null){
            artist.animate().cancel();
            artist.animate().alpha(0.25f).setDuration(90L).withEndAction(()->{
                setPlaybackMixedText(artist,singer);
                artist.animate().alpha(1f).setDuration(190L).start();
            }).start();
        }
        albumInfo.setText("");
        final String base=apiBase;
        playbackIo.execute(() -> {
            try {
                JSONObject response=get(base+"/song/url/v1?id="+id+"&level=exhigh");
                final String currentAlbumName="";
                JSONArray data=response.optJSONArray("data");
                JSONObject first=data==null||data.length()==0?null:data.optJSONObject(0);
                String url=first==null?"":first.optString("url","").trim();
                if(!(url.startsWith("https://")||url.startsWith("http://"))) {
                    runOnUiThread(() -> playbackState.setText("歌曲暂无可用播放地址（可能受版权或接口限制）"));
                    return;
                }
                // Song detail is optional metadata: fetch it independently so it never delays playback.
                io.execute(() -> {
                    try {
                        JSONObject detail=get(base+"/song/detail?ids="+id);
                        JSONArray detailSongs=detail.optJSONArray("songs");
                        JSONObject detailSong=detailSongs==null?null:detailSongs.optJSONObject(0);
                        JSONObject detailAlbum=detailSong==null?null:detailSong.optJSONObject("al");
                        JSONArray detailArtists=detailSong==null?null:detailSong.optJSONArray("ar");
                        JSONObject firstArtist=detailArtists==null||detailArtists.length()==0?null:detailArtists.optJSONObject(0);
                        final String albumName=detailAlbum==null?"":detailAlbum.optString("name","");
                        final long albumId=detailAlbum==null?0:detailAlbum.optLong("id");
                        final long artistId=firstArtist==null?0:firstArtist.optLong("id");
                        runOnUiThread(() -> {
                            if(requestToken!=playbackRequestToken)return;
                            currentAlbumId=albumId;
                            currentArtistId=artistId;
                            if(!currentIsPodcast) {
                                albumInfo.setText(albumName);
                                albumInfo.setVisibility(albumName.isEmpty()?View.GONE:View.VISIBLE);
                                albumInfo.setContentDescription("专辑："+albumName);
                            }
                        });
                    } catch(Exception ignored) {}
                });
                runOnUiThread(() -> {
                    try {
                        if(requestToken!=playbackRequestToken)return;
                        if(player==null) {
                            player=new ExoPlayer.Builder(this).build();
                            player.setRepeatMode(Player.REPEAT_MODE_OFF);
                            player.addListener(new Player.Listener() {
                                @Override public void onPlaybackStateChanged(int state) {
                                    if(playbackState==null)return;
                                    if(state==Player.STATE_READY) playbackState.setText(player!=null&&player.isPlaying()?"正在播放":"已准备就绪");
                                    else if(state==Player.STATE_ENDED) {
                                        if(playbackState!=null) playbackState.setText("播放结束");
                                        long endedDuration=player==null?0:player.getDuration();long endedPosition=player==null?0:player.getCurrentPosition();
                                        if(endedDuration>0&&endedPosition<endedDuration-1500){advancingAfterEnded=false;return;}
                                        if(!advancingAfterEnded) {
                                            advancingAfterEnded=true;
                                            if(repeatMode==Player.REPEAT_MODE_ONE) {
                                                player.seekTo(0);
                                                player.play();
                                                advancingAfterEnded=false;
                                            } else if(queueIndex<queueIds.size()-1) {
                                                playQueueStep(1);
                                            } else if(similarRoamEnabled) {
                                                advancingAfterEnded=false;
                                                loadMoreSimilarRoamSongs();
                                            } else if(heartModeEnabled) {
                                                advancingAfterEnded=false;
                                                loadMoreHeartModeSongs();
                                            } else if(repeatMode==Player.REPEAT_MODE_ALL&&queueIds.size()>1) {
                                                playQueueStep(1);
                                            } else {
                                                advancingAfterEnded=false;
                                            }
                                        }
                                    }
                                    else if(state==Player.STATE_IDLE) playbackState.setText("播放器待机");
                                }
                                @Override public void onPlayerError(androidx.media3.common.PlaybackException error) {
                                    leaveImmersivePlayback();
                                    playbackState.setVisibility(View.VISIBLE);
                                    playbackState.setText("播放失败："+androidx.media3.common.PlaybackException.getErrorCodeName(error.errorCode));
                                }
                                @Override public void onIsPlayingChanged(boolean playing) { if(playbackState!=null) playbackState.setText(playing?"正在播放":"已暂停");if(playPauseView!=null){playPauseView.setText(playing?"Ⅱ":"▶");playPauseView.setContentDescription(playing?"暂停":"播放");} }
                            });
                        }
                        setPlaybackMixedText(title,name);
                        if(currentIsPodcast){setPlaybackMixedText(artist,currentPodcastHost);albumInfo.setText(currentPodcastName);artist.setContentDescription("播主："+currentPodcastHost+"，打开播客主页");albumInfo.setContentDescription("播客专辑："+currentPodcastName+"，打开播客专辑");}
                        else{setPlaybackMixedText(artist,singer);albumInfo.setText(currentAlbumName);artist.setContentDescription("歌手："+singer);albumInfo.setContentDescription("专辑："+currentAlbumName);}
                        albumInfo.setVisibility((currentIsPodcast||!currentAlbumName.isEmpty())?View.VISIBLE:View.GONE);
                        playbackProgress.setProgress(0);
                        advancingAfterEnded=false;
                        player.stop(); player.setMediaItem(MediaItem.fromUri(url)); player.prepare(); player.play();
                    } catch(Exception e) { playbackState.setText("播放器初始化失败："+e.getClass().getSimpleName()); }
                });
            } catch(Exception e) { runOnUiThread(() -> playbackState.setText("获取播放地址失败："+e.getClass().getSimpleName())); }
        });
    }
    private void loadVisiblePlaylistArtwork() {
        if(libraryScroll==null || results==null || results.getChildCount()==0)return;
        int top=libraryScroll.getScrollY()-dp(160);
        int bottom=libraryScroll.getScrollY()+libraryScroll.getHeight()+dp(160);
        for(int i=0;i<results.getChildCount();i++){
            View row=results.getChildAt(i);
            if(row.getBottom()<top || row.getTop()>bottom)continue;
            if(!(row instanceof LinearLayout))continue;
            View first=((LinearLayout)row).getChildAt(0);
            if(!(first instanceof ImageView))continue;
            ImageView thumb=(ImageView)first;
            Object tag=thumb.getTag();
            if(tag instanceof String && ((String)tag).startsWith("pending:")){
                String url=((String)tag).substring(8);
                thumb.setTag(url);
                loadSmallArtwork(url,thumb);
            }
        }
    }
    void loadSmallArtwork(String address, ImageView target) {
        if(address==null || address.trim().isEmpty()) return;
        final String imageUrl=address.trim().replace("http://","https://");
        target.setTag(imageUrl);
        Bitmap cached=thumbnailCache.get(imageUrl);
        if(cached!=null){target.setImageBitmap(cached);return;}
        artworkIo.execute(() -> {
            HttpURLConnection connection=null;
            try {
                Bitmap disk=loadPersistentThumbnail(imageUrl);
                if(disk!=null){thumbnailCache.put(imageUrl,disk);runOnUiThread(() -> {if(imageUrl.equals(target.getTag()))target.setImageBitmap(disk);});return;}
                connection=(HttpURLConnection)new URL(imageUrl).openConnection();
                connection.setConnectTimeout(4500); connection.setReadTimeout(6000);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 7.1.2) AppleWebKit/537.36 Chrome/96.0 Mobile Safari/537.36");
                connection.setRequestProperty("Referer","https://music.163.com/");
                connection.connect();
                if(connection.getResponseCode()<200 || connection.getResponseCode()>=300) throw new IOException("image http "+connection.getResponseCode());
                BitmapFactory.Options options=new BitmapFactory.Options();
                options.inSampleSize=4;
                Bitmap bitmap;
                try(InputStream in=connection.getInputStream()){bitmap=BitmapFactory.decodeStream(in,null,options);}
                if(bitmap!=null){thumbnailCache.put(imageUrl,bitmap);savePersistentThumbnail(imageUrl,bitmap);runOnUiThread(() -> {if(imageUrl.equals(target.getTag()))target.setImageBitmap(bitmap);});}
            } catch(Exception ignored) {
                if(address.startsWith("https://")) {
                    try {
                        HttpURLConnection fallback=(HttpURLConnection)new URL(address.replace("https://","http://")).openConnection();
                        fallback.setConnectTimeout(4500); fallback.setReadTimeout(6000);
                        fallback.setRequestProperty("User-Agent","Mozilla/5.0");
                        BitmapFactory.Options options=new BitmapFactory.Options(); options.inSampleSize=4;
                        Bitmap bitmap;
                        try(InputStream in=fallback.getInputStream()){bitmap=BitmapFactory.decodeStream(in,null,options);}
                        finally{fallback.disconnect();}
                        if(bitmap!=null){thumbnailCache.put(imageUrl,bitmap);savePersistentThumbnail(imageUrl,bitmap);runOnUiThread(() -> {if(imageUrl.equals(target.getTag()))target.setImageBitmap(bitmap);});}
                    } catch(Exception ignoredAgain) {}
                }
            } finally { if(connection!=null) connection.disconnect(); }
        });
    }
    private void showArtworkWithFade(Bitmap bitmap) {
        if(cover==null || coverFrame==null || bitmap==null)return;
        cover.animate().cancel();
        if(cover.getVisibility()!=View.VISIBLE || cover.getDrawable()==null) {
            cover.setImageBitmap(bitmap);
            cover.setAlpha(0f);
            cover.setVisibility(View.VISIBLE);
            coverFrame.setVisibility(View.VISIBLE);
            cover.animate().alpha(1f).setDuration(360L).start();
            return;
        }
        cover.animate().alpha(0.18f).setDuration(150L).withEndAction(() -> {
            cover.setImageBitmap(bitmap);
            cover.animate().alpha(1f).setDuration(420L).start();
        }).start();
        coverFrame.setVisibility(View.VISIBLE);
    }
    void loadArtwork(String address) {
        final int request=++artworkRequestToken;
        final String original=address==null?"":address.trim().replace("http://","https://");
        if(original.isEmpty())return;
        final boolean podcastArtwork=currentIsPodcast;
        final String cacheKey=podcastArtwork?original+"#podcast-hd":original;
        Bitmap cached=artworkCache.get(cacheKey);
        if(cached!=null){showArtworkWithFade(cached);extractColor(cached);return;}
        artworkIo.execute(() -> {
            HttpURLConnection c=null;
            try {
                Bitmap disk=podcastArtwork?loadPersistentPodcastArtwork(original):loadPersistentArtwork(original,1);
                if(disk!=null){artworkCache.put(cacheKey,disk);runOnUiThread(() -> {if(request==artworkRequestToken){showArtworkWithFade(disk);extractColor(disk);}});return;}
                // Always replace any low-resolution URL parameter for playback artwork.
                String optimized=highResolutionArtworkUrl(original);
                c=(HttpURLConnection)new URL(optimized).openConnection();
                c.setConnectTimeout(4500); c.setReadTimeout(6000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 7.1.2) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36");
                c.setRequestProperty("Referer","https://music.163.com/");
                BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=1;
                Bitmap bitmap;
                try(InputStream in=c.getInputStream()){bitmap=BitmapFactory.decodeStream(in,null,options);}
                if(bitmap!=null){
                    artworkCache.put(cacheKey,bitmap);
                    if(podcastArtwork)savePersistentPodcastArtwork(original,bitmap);else savePersistentArtwork(original,bitmap);
                    runOnUiThread(() -> {
                        if(request!=artworkRequestToken)return;
                        showArtworkWithFade(bitmap);
                        extractColor(bitmap);
                    });
                }
            } catch(Exception ignored) {
            } finally {if(c!=null)c.disconnect();}
        });
    }
    void startSecurityVerification(JSONObject challenge, String base) {
        if (securityVerificationStarted) return;
        JSONObject v = challenge.optJSONObject("verification");
        if (v == null) v = challenge.optJSONObject("data");
        if (v == null) v = new JSONObject();
        String verifyId = v.optString("vid", v.optString("verifyId", ""));
        String verifyType = v.optString("type", v.optString("verifyType", ""));
        String verifyToken = v.optString("token", v.optString("verifyToken", ""));
        JSONObject verifyParams = v.optJSONObject("params");
        String eventId = verifyParams == null ? v.optString("evid", "") : verifyParams.optString("event_id", "");
        String verifySign = verifyParams == null ? v.optString("sign", "") : verifyParams.optString("sign", "");
        String challengeCookie = challenge.optString("challengeCookie", "");
        if (verifyId.isEmpty() || verifyType.isEmpty() || verifyToken.isEmpty() || eventId.isEmpty() || verifySign.isEmpty() || challengeCookie.isEmpty()) {
            runOnUiThread(() -> status.setText("网易云要求安全验证，但验证参数不完整。请重新获取二维码后再试。"));
            return;
        }
        securityVerificationStarted = true;
        io.execute(() -> {
            try {
                String endpoint = base + "/verify/getQr?vid=" + URLEncoder.encode(verifyId, "UTF-8")
                    + "&type=" + URLEncoder.encode(verifyType, "UTF-8")
                    + "&token=" + URLEncoder.encode(verifyToken, "UTF-8")
                    + "&evid=" + URLEncoder.encode(eventId, "UTF-8")
                    + "&sign=" + URLEncoder.encode(verifySign, "UTF-8")
                    + "&cookie=" + URLEncoder.encode(challengeCookie, "UTF-8");
                JSONObject response = getFollowingRedirects(endpoint);
                int responseCode = response.optInt("code", 200);
                if (responseCode != 200) throw new IOException("网易云验证二维码接口拒绝请求："+apiError(response));
                JSONObject data = response.optJSONObject("data");
                if (data == null) data = response;
                String dataUrl = data.optString("dataurl", data.optString("dataUrl", data.optString("qrimg", "")));
                String qrValue = data.optString("qr", data.optString("qrCode", ""));
                String challengeSessionCookie = response.optString("challengeCookie", challengeCookie);
                if (dataUrl.startsWith("data:image")) dataUrl = dataUrl.substring(dataUrl.indexOf(',') + 1);
                if (dataUrl.startsWith("http://") || dataUrl.startsWith("https://")) {
                    HttpURLConnection connection = (HttpURLConnection)new URL(dataUrl).openConnection();
                    connection.setConnectTimeout(12000); connection.setReadTimeout(12000);
                    Bitmap bitmap;
                    try (InputStream in = connection.getInputStream()) { bitmap = BitmapFactory.decodeStream(in); }
                    finally { connection.disconnect(); }
                    if (bitmap != null) runOnUiThread(() -> {
                        qr.setImageBitmap(bitmap);
                        status.setText("请使用网易云音乐 APP 扫描上方验证二维码，完成后本应用会自动继续登录");
                        status.setOnClickListener(null);
                    });
                } else if (!dataUrl.isEmpty()) {
                    byte[] bytes = Base64.decode(dataUrl.replaceAll("\\s", ""), Base64.DEFAULT);
                    Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    if (bitmap == null) throw new IOException("无法解析验证二维码图片");
                    runOnUiThread(() -> {
                        qr.setImageBitmap(bitmap);
                        status.setText("请使用网易云音乐 APP 扫描上方验证二维码，完成后本应用会自动继续登录");
                        status.setOnClickListener(null);
                    });
                } else {
                    throw new IOException("网易云验证接口没有返回二维码图片");
                }
                if (qrValue.isEmpty()) throw new IOException("网易云验证接口没有返回二维码状态标识");
                final String qrToken = qrValue;
                securityPoller = Executors.newSingleThreadScheduledExecutor();
                securityPoller.scheduleAtFixedRate(() -> {
                    try {
                        JSONObject state = get(base + "/verify/qrcodestatus?qr=" + URLEncoder.encode(qrToken, "UTF-8")
                            + "&cookie=" + URLEncoder.encode(challengeSessionCookie, "UTF-8")
                            + "&timestamp=" + System.currentTimeMillis());
                        int stateCode = state.optInt("code", 200);
                        if (stateCode != 200) {
                            if (securityPoller != null) securityPoller.shutdown();
                            securityVerificationStarted = false;
                            runOnUiThread(() -> status.setText("网易云验证状态查询失败："+apiError(state)+"。请勿重复扫码，稍后重试。"));
                            return;
                        }
                        JSONObject stateData = state.optJSONObject("data");
                        if (stateData == null) stateData = state;
                        int qrCodeStatus = stateData.optInt("qrCodeStatus", -1);
                        int detailReason = stateData.optInt("detailReason", 0);
                        if (qrCodeStatus == 20) {
                            if (securityPoller != null) securityPoller.shutdown();
                            securityVerificationStarted = false;
                            runOnUiThread(() -> status.setText("安全验证已通过，正在继续登录…"));
                            if (!pendingPhoneCaptchaPhone.isEmpty()) {
                                String retryPhone = pendingPhoneCaptchaPhone;
                                String retryCode = pendingPhoneCaptchaCode;
                                pendingPhoneCaptchaPhone = "";
                                pendingPhoneCaptchaCode = "";
                                if (!retryCode.isEmpty()) performPhoneCaptchaLogin(retryPhone, retryCode);
                                else sendPhoneCaptcha(retryPhone);
                            } else if (pendingPasswordLogin) {
                                boolean retryEmail = pendingPasswordLoginEmail;
                                String retryAccount = pendingPasswordAccount;
                                String retrySecret = pendingPasswordSecret;
                                pendingPasswordLogin = false;
                                pendingPasswordAccount = "";
                                pendingPasswordSecret = "";
                                performPasswordLogin(retryEmail, retryAccount, retrySecret);
                            } else {
                                check(base);
                            }
                        } else if (qrCodeStatus == 21) {
                            if (securityPoller != null) securityPoller.shutdown();
                            securityVerificationStarted = false;
                            runOnUiThread(() -> status.setText("安全验证二维码已失效，请重新获取登录二维码"));
                        } else if (detailReason == 303) {
                            if (securityPoller != null) securityPoller.shutdown();
                            securityVerificationStarted = false;
                            runOnUiThread(() -> status.setText("验证账号不一致，请使用触发验证的网易云账号扫描"));
                        } else if (qrCodeStatus == 10) {
                            runOnUiThread(() -> status.setText("验证二维码已扫描，请在网易云音乐 APP 中确认"));
                        }
                    } catch (Exception ignored) { }
                }, 0, 3, TimeUnit.SECONDS);
            } catch (Exception e) {
                securityVerificationStarted = false;
                String reason = exceptionSummary(e);
                runOnUiThread(() -> status.setText("无法生成网易云安全验证二维码：" + reason + "。请重新获取登录二维码"));
            }
        });
    }
    void check(String base) {
        if(manualLoginMode) { if(poller!=null) poller.shutdownNow(); return; }
        try {
            JSONObject j=new NeteaseEapiClient(this).qrCheck(qrKey);
            int code=j.optInt("code",-1);
            String msg;
            if(code==801) msg="等待扫码…";
            else if(code==802) msg="已扫码，请在手机确认";
            else if(code==803) msg="登录成功，会话已保存";
            else if(code==800) msg="二维码已过期，请重新获取";
            else if(code==-462) msg="网易云要求安全验证，正在生成可用的验证二维码…";
            else msg="登录接口返回异常："+apiError(j);
            if(code==803) {
                try {
                    JSONObject account=get(base+"/user/account");
                    JSONObject profile=account.optJSONObject("profile");
                    String nickname=profile==null?"网易云账号":profile.optString("nickname","网易云账号");
                    if(profile!=null) accountUid=profile.optLong("userId",0);
                    final String loggedInName=nickname;
                    runOnUiThread(() -> showLoggedIn(loggedInName));
                    msg="登录成功："+nickname+"（会话已保存）";
                } catch(Exception accountError) {
                    runOnUiThread(() -> showLoggedIn("网易云账号"));
                    msg="扫码成功；账号信息暂时无法读取";
                }
            }
            final String displayMsg=msg;
            if(code!=803) runOnUiThread(() -> {
                status.setText(displayMsg);
                status.setOnClickListener(null);
            });
            if(code==-462) {
                startSecurityVerification(j, base);
                // Do not keep re-triggering the same challenge while its QR session is being created.
                if (poller != null) poller.shutdown();
            }
            // Keep polling after a NetEase -462 challenge. Once the user completes the\n            // official verification page and returns, the next check can finish login.\n            if((code==803 || code==800) && poller!=null) poller.shutdown();
        } catch(Exception e) {
            String reason=exceptionSummary(e);
            runOnUiThread(() -> status.setText("连接服务失败，正在重试："+reason));
        }
    }
    JSONObject getFollowingRedirects(String address) throws Exception {
        URL current = new URL(address);
        String originalHost = current.getHost();
        for (int redirects = 0; redirects <= 5; redirects++) {
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 7.1.2) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36");
            connection.setRequestProperty("Accept", "application/json, text/plain, */*");
            connection.setRequestProperty("Referer", "https://music.163.com/");
            String savedCookie = getSharedPreferences("netease_session", MODE_PRIVATE).getString("cookie", "");
            if (savedCookie.length() > 0 && current.getHost().equalsIgnoreCase(originalHost)) {
                connection.setRequestProperty("Cookie", savedCookie);
            }
            int responseCode = connection.getResponseCode();
            if (responseCode == HttpURLConnection.HTTP_MOVED_PERM
                    || responseCode == HttpURLConnection.HTTP_MOVED_TEMP
                    || responseCode == HttpURLConnection.HTTP_SEE_OTHER
                    || responseCode == 307 || responseCode == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.trim().isEmpty()) throw new IOException("HTTP " + responseCode + "，但服务器没有提供重定向地址");
                if (redirects == 5) throw new IOException("验证接口重定向次数过多");
                current = new URL(current, location);
                continue;
            }
            InputStream stream = (responseCode >= 200 && responseCode < 300)
                    ? connection.getInputStream() : connection.getErrorStream();
            if (stream == null) {
                connection.disconnect();
                throw new IOException("验证接口 HTTP " + responseCode);
            }
            try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                String body = new String(out.toByteArray(), "UTF-8");
                if (responseCode < 200 || responseCode >= 300) {
                    throw new IOException("验证接口 HTTP " + responseCode + "：" + body.substring(0, Math.min(body.length(), 180)));
                }
                return new JSONObject(body);
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("验证接口重定向失败");
    }

    JSONObject get(String address) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(20000); c.setRequestMethod("GET");
        String savedCookie=getSharedPreferences("netease_session",MODE_PRIVATE).getString("cookie","");
        if(savedCookie.length()>0) c.setRequestProperty("Cookie",savedCookie);
        int code=c.getResponseCode();
        InputStream responseStream=(code>=200 && code<300)?c.getInputStream():c.getErrorStream();
        if(responseStream==null) throw new IOException("HTTP "+code);
        try(InputStream in=responseStream; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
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
    @Override protected void onDestroy() { progressHandler.removeCallbacks(progressUpdater); super.onDestroy(); io.shutdownNow(); playbackIo.shutdownNow(); artworkIo.shutdownNow(); if(poller!=null)poller.shutdownNow(); if(securityPoller!=null)securityPoller.shutdownNow(); if(player!=null)player.release(); }
    static class ValueAnimatorCompat {
        static void animate(Context c, View v, int from, int to) {
            android.animation.ValueAnimator a=android.animation.ValueAnimator.ofObject(new android.animation.ArgbEvaluator(),from,to);
            a.setDuration(600); a.addUpdateListener(x->v.setBackgroundColor((Integer)x.getAnimatedValue())); a.start();
        }
    }
}
