package com.arcanevault.mobile;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import androidx.work.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Application-owned catalog work; no Activity or WebView dependency. */
public final class CatalogSyncWorker extends Worker {
    private static final String MANUAL="scryfall-manual", AUTO="scryfall-auto";
    private static final String CHANNEL="scryfall_sync";
    private static final int PROGRESS=1701, COMPLETE=1702;
    static final AtomicBoolean RUNNING=new AtomicBoolean();
    private volatile Thread importing;
    public CatalogSyncWorker(Context context, WorkerParameters params){super(context,params);}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("scryfall_background",Context.MODE_PRIVATE);}
    public static void requestNotifications(Activity a){
        if(Build.VERSION.SDK_INT>=33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
            && !prefs(a).getBoolean("permissionAsked",false)){
            prefs(a).edit().putBoolean("permissionAsked",true).apply();
            a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},170);
        }
    }
    static boolean enqueue(Context c,CatalogStore store,boolean force){
        try{if(RUNNING.get()||store.status().optBoolean("busy"))return false;}catch(Exception ignored){}
        OneTimeWorkRequest request=new OneTimeWorkRequest.Builder(CatalogSyncWorker.class)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(new Data.Builder().putBoolean("force",force).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.MINUTES)
            .build();
        WorkManager.getInstance(c).enqueueUniqueWork(MANUAL,ExistingWorkPolicy.KEEP,request);
        return true;
    }
    static void schedule(Context c){
        SharedPreferences p=prefs(c);
        WorkManager wm=WorkManager.getInstance(c);
        if(!p.getBoolean("automatic",true)){wm.cancelUniqueWork(AUTO);return;}
        long hours=p.getInt("hours",24);
        PeriodicWorkRequest request=new PeriodicWorkRequest.Builder(CatalogSyncWorker.class,hours,TimeUnit.HOURS)
            .setInitialDelay(hours,TimeUnit.HOURS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.MINUTES)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(p.getBoolean("wifi",true)?NetworkType.UNMETERED:NetworkType.CONNECTED).build())
            .build();
        wm.enqueueUniquePeriodicWork(AUTO,ExistingPeriodicWorkPolicy.UPDATE,request);
    }
    static void settings(Activity a){
        SharedPreferences p=prefs(a);
        String[] labels={"Automatic sync","Unmetered network only (Wi-Fi)","Completion notifications","Failure notifications"};
        String[] keys={"automatic","wifi","completion","failure"};
        boolean[] values=new boolean[4];
        for(int i=0;i<4;i++)values[i]=p.getBoolean(keys[i],true);
        new AlertDialog.Builder(a).setTitle("Scryfall background sync")
            .setMultiChoiceItems(labels,values,(d,i,checked)->values[i]=checked)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Save",(d,w)->{
                SharedPreferences.Editor edit=p.edit();
                for(int i=0;i<4;i++)edit.putBoolean(keys[i],values[i]);
                edit.apply();schedule(a);NativePriceWorker.schedule(a);MarketFeedWorker.schedule(a);requestNotifications(a);
            }).setNeutralButton("Frequency",(d,w)->{
                int[] hours={12,24,48,168};
                String[] names={"Every 12 hours","Daily","Every 2 days","Weekly"};
                int selected=1;for(int i=0;i<hours.length;i++)if(hours[i]==p.getInt("hours",24))selected=i;
                new AlertDialog.Builder(a).setTitle("Automatic sync frequency")
                    .setSingleChoiceItems(names,selected,(dialog,i)->{
                        p.edit().putInt("hours",hours[i]).apply();schedule(a);dialog.dismiss();
                    }).setNegativeButton("Cancel",null).show();
            }).show();
    }
    private NotificationManager manager(){
        NotificationManager nm=getApplicationContext().getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"Scryfall synchronization",NotificationManager.IMPORTANCE_DEFAULT));
        return nm;
    }
    private Notification.Builder notification(String title,String detail){
        Context c=getApplicationContext();
        PendingIntent open=PendingIntent.getActivity(c,0,new Intent(c,MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title).setContentText(detail).setContentIntent(open).setOnlyAlertOnce(true);
    }
    private ForegroundInfo foreground(JSONObject status){
        long bytes=status.optLong("downloadedBytes"), expected=status.optLong("expectedBytes");
        int percent=expected>0?(int)Math.min(99,bytes*100.0/expected):0;
        Notification n=notification("Syncing Scryfall catalog",status.optString("phase","Preparing catalog"))
            .setOngoing(true).setProgress(100,percent,expected<=0||status.optString("phase").contains("Finalizing")).build();
        return Build.VERSION.SDK_INT>=29?new ForegroundInfo(PROGRESS,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC):new ForegroundInfo(PROGRESS,n);
    }
    @Override public Result doWork(){
        if(!RUNNING.compareAndSet(false,true))return Result.retry();
        ScheduledExecutorService timer=null;
        try{
            manager();
            setForegroundAsync(foreground(new JSONObject())).get();
            CatalogStore catalog=CatalogStore.shared(getApplicationContext());
            importing=Thread.currentThread();
            if(isStopped())return Result.failure();
            timer=Executors.newSingleThreadScheduledExecutor();
            timer.scheduleWithFixedDelay(()->{
                try{if(!isStopped())setForegroundAsync(foreground(catalog.status()));}catch(Exception ignored){}
            },1,2,TimeUnit.SECONDS);
            boolean ok=catalog.runBackgroundSync(getInputData().getBoolean("force",false));
            timer.shutdownNow();
            if(isStopped())return Result.failure();
            JSONObject state=catalog.status();
            boolean unchanged=state.optBoolean("unchanged");
            boolean retry=!ok&&state.optBoolean("retryable")&&getRunAttemptCount()<2;
            SyncHistory.record(getApplicationContext(),unchanged?"Up to date":ok?"Updated":retry?"Retry scheduled":"Failed",
                ok?(unchanged?"No new Scryfall dataset":state.optInt("printings")+" printings indexed"):state.optString("error","Unknown error"));
            if(retry)return Result.retry();
            if(!unchanged&&prefs(getApplicationContext()).getBoolean(ok?"completion":"failure",true)){
                try{manager().notify(COMPLETE,notification(ok?"Scryfall sync complete":"Scryfall sync failed",
                    ok?state.optInt("printings")+" printings indexed.":state.optString("error","Open Arcane Vault to retry."))
                    .setAutoCancel(true).build());}catch(SecurityException ignored){}
            }
            return ok?Result.success():Result.failure();
        }catch(Exception e){
            android.util.Log.e("ArcaneVault","Background Scryfall sync failed",e);
            if(!isStopped())SyncHistory.record(getApplicationContext(),"Failed",e.getMessage()==null?"Background execution failed":e.getMessage());
            if(!isStopped()&&prefs(getApplicationContext()).getBoolean("failure",true))
                try{manager().notify(COMPLETE,notification("Scryfall sync failed","Open Arcane Vault to retry.").setAutoCancel(true).build());}catch(Exception ignored){}
            return Result.failure();
        }finally{if(timer!=null)timer.shutdownNow();importing=null;RUNNING.set(false);}
    }
    @Override public void onStopped(){
        Thread t=importing;if(t!=null)t.interrupt();
        super.onStopped();
    }
}
