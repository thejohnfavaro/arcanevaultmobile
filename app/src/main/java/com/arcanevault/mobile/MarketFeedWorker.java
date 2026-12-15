package com.arcanevault.mobile;

import android.app.*;
import android.content.*;
import android.util.JsonReader;
import androidx.work.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.concurrent.TimeUnit;

/** Separate MTGJSON retail quote preview. Does not alter Scryfall valuations. */
public final class MarketFeedWorker extends Worker {
    private static final String BASE="https://mtgjson.com/api/v5/";
    private static final String[] MARKETS={"tcgplayer","cardkingdom","cardmarket"};
    private static final String[] FINISHES={"normal","foil","etched"};
    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING=new java.util.concurrent.atomic.AtomicBoolean();
    public MarketFeedWorker(Context c,WorkerParameters p){super(c,p);}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("mtgjson_market_v1",Context.MODE_PRIVATE);}
    static String summary(Context c){return prefs(c).getString("status","Not synced — independent market price preview");}
    static String dashboardSummary(Context c){if(RUNNING.get())return prefs(c).getString("phase","Syncing market prices");String outcome=prefs(c).getString("lastOutcome","");return outcome.isEmpty()?summary(c).split("\\n",2)[0]:outcome;}
    static void enqueue(Context c){WorkManager.getInstance(c).enqueueUniqueWork("mtgjson-market",ExistingWorkPolicy.KEEP,
        new OneTimeWorkRequest.Builder(MarketFeedWorker.class).setInputData(new Data.Builder().putBoolean("manual",true).build()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,15,TimeUnit.MINUTES).setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build());}
    static void request(Activity a){CatalogSyncWorker.requestNotifications(a);enqueue(a);show(a);}
    private NotificationManager manager(){
        NotificationManager nm=getApplicationContext().getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("market_sync","Marketplace synchronization",NotificationManager.IMPORTANCE_LOW));return nm;
    }
    private Notification.Builder notification(String title,String detail){
        Context c=getApplicationContext();
        PendingIntent open=PendingIntent.getActivity(c,0,new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(c,"market_sync").setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle(title).setContentText(detail).setStyle(new Notification.BigTextStyle().bigText(detail)).setContentIntent(open).setOnlyAlertOnce(true);
    }
    private ForegroundInfo foreground(String detail){
        Notification n=notification("Syncing marketplace prices",detail).setOngoing(true).setProgress(0,0,true).build();
        return android.os.Build.VERSION.SDK_INT>=29?new ForegroundInfo(1711,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC):new ForegroundInfo(1711,n);
    }
    private boolean foregroundActive;
    private void phase(String detail){
        prefs(getApplicationContext()).edit().putString("phase",detail).apply();
        setProgressAsync(new Data.Builder().putString("phase",detail).build());
        try{if(foregroundActive)manager().notify(1711,foreground(detail).getNotification());}catch(Exception ignored){}
    }
    private void finish(boolean ok,String detail){
        prefs(getApplicationContext()).edit().putString("lastOutcome",(ok?"Completed: ":"Failed: ")+detail).putString("lastAttempt",Instant.now().toString()).apply();
        try{manager().notify(1712,notification(ok?"Marketplace sync complete":"Marketplace sync failed",detail).setAutoCancel(true).build());}catch(Exception ignored){}
    }
    private static String describe(List<WorkInfo> jobs,boolean periodic){
        if(jobs==null)return "";
        for(WorkInfo job:jobs)if(job.getState()==WorkInfo.State.RUNNING)return "Running: "+job.getProgress().getString("phase");
        for(WorkInfo job:jobs)if(job.getState()==WorkInfo.State.ENQUEUED&&!periodic)return "Queued — waiting for Android/network";
        for(WorkInfo job:jobs)if(job.getState()==WorkInfo.State.BLOCKED&&!periodic)return "Waiting for prerequisite work";
        return "";
    }

    static void schedule(Context c){
        WorkManager wm=WorkManager.getInstance(c);
        if(!prefs(c).getBoolean("automatic",true)){wm.cancelUniqueWork("mtgjson-market-auto");return;}
        boolean wifi=c.getSharedPreferences("scryfall_background",Context.MODE_PRIVATE).getBoolean("wifi",true);
        wm.enqueueUniquePeriodicWork("mtgjson-market-auto",ExistingPeriodicWorkPolicy.UPDATE,
            new PeriodicWorkRequest.Builder(MarketFeedWorker.class,24,TimeUnit.HOURS).setInitialDelay(2,TimeUnit.HOURS).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,15,TimeUnit.MINUTES)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(wifi?NetworkType.UNMETERED:NetworkType.CONNECTED).build()).build());
    }
    static void settings(Activity a){new AlertDialog.Builder(a).setTitle("Marketplace pricing").setMessage("Daily market price updates use the background network preference. Scryfall remains the collection valuation source.")
        .setPositiveButton(prefs(a).getBoolean("automatic",true)?"Disable automatic":"Enable automatic",(d,w)->{prefs(a).edit().putBoolean("automatic",!prefs(a).getBoolean("automatic",true)).apply();schedule(a);})
        .setNeutralButton("History",(d,w)->history(a)).setNegativeButton("Close",null).show();}
    static void history(Activity a){try{JSONArray rows=new JSONArray(prefs(a).getString("history","[]"));String[] labels=new String[rows.length()];for(int i=0;i<rows.length();i++){JSONObject row=rows.getJSONObject(i);labels[i]=row.optString("day")+" • "+row.optString("market")+" "+row.optString("currency")+" "+String.format(Locale.US,"%,.2f",row.optDouble("total"))+" • "+row.optInt("rows")+" priced rows";}new AlertDialog.Builder(a).setTitle("Marketplace valuation history").setItems(labels,null).setPositiveButton("Close",null).show();}catch(Exception ignored){}}
    static String detail(Context c,String id){try{JSONObject row=new JSONObject(prefs(c).getString("quotes","{}")).optJSONObject(id.toLowerCase(Locale.ROOT));if(row==null)return "Market prices unavailable for this printing";StringBuilder b=new StringBuilder();for(int i=0;i<MARKETS.length;i++){JSONObject market=row.optJSONObject(MARKETS[i]);if(market==null)continue;for(String finish:FINISHES){JSONObject q=market.optJSONObject(finish);if(q==null)continue;if(b.length()>0)b.append("\n");b.append(MARKETS[i]).append(" · ").append(finish).append(": ").append(i==2?"EUR ":"USD ").append(String.format(Locale.US,"%.2f",q.optDouble("value"))).append(" · ").append(q.optString("date"));}}return b.length()==0?"No market quotes available":b.toString();}catch(Exception e){return "Market prices unavailable";}}
    static void show(Activity a){
        android.widget.TextView label=new android.widget.TextView(a);label.setPadding(24,16,24,16);
        android.widget.ScrollView scroll=new android.widget.ScrollView(a);scroll.addView(label);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("Marketplace sync status").setView(scroll)
            .setPositiveButton("Close",null).setNeutralButton("Sync now",null).create();
        android.os.Handler handler=new android.os.Handler(android.os.Looper.getMainLooper());
        java.util.concurrent.ExecutorService reader=java.util.concurrent.Executors.newSingleThreadExecutor();
        Runnable tick=new Runnable(){public void run(){
            if(!dialog.isShowing()||a.isFinishing())return;
            reader.execute(()->{
                String state="";
                try{
                    WorkManager wm=WorkManager.getInstance(a);
                    List<WorkInfo> manual=wm.getWorkInfosForUniqueWork("mtgjson-market").get(3,TimeUnit.SECONDS);
                    List<WorkInfo> auto=wm.getWorkInfosForUniqueWork("mtgjson-market-auto").get(3,TimeUnit.SECONDS);
                    String active=describe(auto,true);state=active.isEmpty()?describe(manual,false):active;
                    if(state.isEmpty())state="Idle";
                    if(state.startsWith("Running"))state="Running — "+prefs(a).getString("phase","Starting");
                    if(state.equals("Idle"))for(WorkInfo job:manual)if(job.getState()==WorkInfo.State.FAILED){state="Last manual request failed";break;}
                }catch(Exception e){state="Unable to query Android job status";}
                final String message=state+"\n\n"+prefs(a).getString("lastOutcome","No completed attempt recorded")+"\n"+prefs(a).getString("lastAttempt","")+"\n\nLast successful snapshot:\n"+summary(a);
                handler.post(()->{if(dialog.isShowing()){label.setText(message);handler.postDelayed(this,1500);}});
            });
        }};
        dialog.setOnDismissListener(d->{handler.removeCallbacks(tick);reader.shutdownNow();});
        dialog.show();dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{CatalogSyncWorker.requestNotifications(a);enqueue(a);});
        tick.run();
    }
    private static final class FeedHttpException extends IOException {final int code;FeedHttpException(int code){super("MTGJSON HTTP "+code);this.code=code;}}
    static boolean retryable(Exception e){if(e instanceof FeedHttpException){int code=((FeedHttpException)e).code;return code==408||code==429||code>=500;}return e instanceof java.net.SocketTimeoutException||e instanceof java.net.UnknownHostException||e instanceof java.net.ConnectException||e instanceof java.net.SocketException||e instanceof java.io.EOFException||e instanceof java.io.InterruptedIOException;}
    private interface Entry {void accept(String id,JSONObject row)throws Exception;}
    private void stream(String file,Entry callback)throws Exception{
        HttpURLConnection conn=(HttpURLConnection)new URL(BASE+file+".json.gz").openConnection();
        conn.setConnectTimeout(20000);conn.setReadTimeout(60000);conn.setRequestProperty("User-Agent","ArcaneVault/2.1 market feed");
        try{
            int code=conn.getResponseCode();if(code!=200)throw new FeedHttpException(code);
            try(JsonReader r=new JsonReader(new InputStreamReader(new GZIPInputStream(conn.getInputStream()),StandardCharsets.UTF_8))){
                r.beginObject();boolean found=false;
                while(r.hasNext()){
                    if(!r.nextName().equals("data")){r.skipValue();continue;}
                    found=true;r.beginObject();
                    int processed=0;
                    while(r.hasNext()){if(isStopped())throw new InterruptedIOException();String id=r.nextName();callback.accept(id,object(r));if(++processed%5000==0)phase(file+" — "+processed+" records scanned");}
                    r.endObject();
                }
                r.endObject();if(!found)throw new IOException("Missing MTGJSON data");
            }
        }finally{conn.disconnect();}
    }
    private static JSONObject object(JsonReader r)throws Exception{
        JSONObject o=new JSONObject();r.beginObject();while(r.hasNext()){String k=r.nextName();switch(r.peek()){
            case BEGIN_OBJECT:o.put(k,object(r));break;
            case STRING:case NUMBER:o.put(k,r.nextString());break;
            case BOOLEAN:o.put(k,r.nextBoolean());break;
            default:r.skipValue();
        }}r.endObject();return o;
    }
    private static android.util.AtomicFile mappingFile(Context c){return new android.util.AtomicFile(new File(c.getFilesDir(),"market-identifiers.json"));}
    private static JSONObject readMapping(Context c)throws Exception{
        android.util.AtomicFile f=mappingFile(c);
        if(f.getBaseFile().exists())return new JSONObject(new String(f.readFully(),StandardCharsets.UTF_8));
        return new JSONObject(prefs(c).getString("mapping","{}"));
    }
    private static void saveMapping(Context c,JSONObject mapping)throws Exception{
        android.util.AtomicFile f=mappingFile(c);FileOutputStream out=f.startWrite();
        try{out.write(mapping.toString().getBytes(StandardCharsets.UTF_8));f.finishWrite(out);}
        catch(Exception e){f.failWrite(out);throw e;}
        prefs(c).edit().remove("mapping").apply();
    }
    @Override public Result doWork(){
        Context c=getApplicationContext();
        if(CatalogSyncWorker.RUNNING.get()||!RUNNING.compareAndSet(false,true))return Result.retry();
        long started=android.os.SystemClock.elapsedRealtime();
        try{
            manager();
            // Background starts can be denied by Android. Continue as ordinary bounded work instead of failing before downloading.
            try{setForegroundAsync(foreground("Preparing local inventory")).get(20,TimeUnit.SECONDS);foregroundActive=true;}catch(Exception e){android.util.Log.w("ArcaneVault","Market foreground unavailable",e);}
            phase("Preparing local inventory");
            JSONArray inventory=new JSONArray(c.getSharedPreferences("arcane_vault_collections_v1",Context.MODE_PRIVATE).getString("vault_physicalCollectionV1","[]"));
            Map<String,List<JSONObject>> owned=new HashMap<>();
            for(int i=0;i<inventory.length();i++){JSONObject row=inventory.optJSONObject(i);if(row==null||row.optInt("qty")<=0)continue;String id=row.optString("scryfallId").trim().toLowerCase(Locale.ROOT);if(id.matches("[0-9a-f-]{36}"))owned.computeIfAbsent(id,k->new ArrayList<>()).add(row);}
            Map<String,String> catalogNames=CatalogStore.shared(c).marketPrintingNames();
            Set<String> wanted=new HashSet<>(owned.keySet());wanted.addAll(catalogNames.keySet());
            if(wanted.isEmpty())throw new IOException("Sync the local card catalog first");
            JSONObject cached=readMapping(c);Set<String> missing=new HashSet<>(wanted);Map<String,String> mapping=new HashMap<>();
            for(String id:wanted){String uuid=cached.optString(id);if(!uuid.isEmpty()){mapping.put(uuid,id);missing.remove(id);}}
            if(!missing.isEmpty())phase("Downloading and matching printing identifiers");
            if(!missing.isEmpty())stream("AllIdentifiers",(uuid,row)->{JSONObject ids=row.optJSONObject("identifiers");if(ids==null)return;String id=ids.optString("scryfallId").toLowerCase(Locale.ROOT);if(missing.contains(id)){String prior=cached.optString(id);if(prior.isEmpty())cached.put(id,uuid);else if(!prior.equals(uuid))cached.put(id,"AMBIGUOUS");}});
            if(!missing.isEmpty())saveMapping(c,cached);
            mapping.clear();for(String id:wanted){String uuid=cached.optString(id);if(uuid.matches("[0-9a-f-]{36}"))mapping.put(uuid,id);}
            JSONObject quotes=new JSONObject();JSONObject deckPrices=new JSONObject();double[] totals=new double[3];int[] counts=new int[3];
            phase("Downloading marketplace price feed");
            stream("AllPricesToday",(uuid,row)->{
                String id=mapping.get(uuid);if(id==null)return;JSONObject paper=row.optJSONObject("paper");if(paper==null)return;
                JSONObject printing=new JSONObject();
                for(int m=0;m<MARKETS.length;m++){JSONObject market=paper.optJSONObject(MARKETS[m]);if(market==null||!market.optString("currency").equalsIgnoreCase(m==2?"EUR":"USD"))continue;JSONObject retail=market.optJSONObject("retail");if(retail==null)continue;
                    JSONObject prices=new JSONObject();for(String finish:FINISHES){JSONObject dates=retail.optJSONObject(finish);if(dates==null)continue;String latest="";Iterator<String> keys=dates.keys();while(keys.hasNext()){String date=keys.next();if(date.compareTo(latest)>0)latest=date;}double value=dates.optDouble(latest,Double.NaN);if(Double.isFinite(value)&&value>0&&value<10000000)prices.put(finish,new JSONObject().put("value",value).put("date",latest));}
                    if(prices.length()==0)continue;printing.put(MARKETS[m],prices);
                    for(JSONObject card:owned.getOrDefault(id,Collections.emptyList())){String f=card.optString("finish","nonfoil").toLowerCase(Locale.ROOT);JSONObject quote=prices.optJSONObject(f.equals("nonfoil")?"normal":f);if(quote!=null){totals[m]+=quote.getDouble("value")*card.optInt("qty");counts[m]++;}}
                 }if(printing.length()>0){
                    if(owned.containsKey(id))quotes.put(id,printing);
                    String name=catalogNames.get(id);
                    if(name!=null){
                        JSONObject marketPrices=deckPrices.optJSONObject(name);
                        if(marketPrices==null){marketPrices=new JSONObject();deckPrices.put(name,marketPrices);}
                        for(String marketName:MARKETS){
                            JSONObject market=printing.optJSONObject(marketName);
                            JSONObject normal=market==null?null:market.optJSONObject("normal");
                            if(normal==null)continue;
                            JSONObject prior=marketPrices.optJSONObject(marketName);
                            if(prior==null||normal.optDouble("value")<prior.optDouble("value"))
                                marketPrices.put(marketName,new JSONObject(normal.toString()).put("id",id));
                        }
                    }
                }
            });
            if(quotes.length()==0&&deckPrices.length()==0)throw new IOException("No matched market quotes; previous snapshot retained");
            StringBuilder status=new StringBuilder("Market preview • ").append(Instant.now()).append("\n").append(mapping.size()).append(" / ").append(wanted.size()).append(" unique printing IDs mapped");
            for(int i=0;i<MARKETS.length;i++)status.append("\n").append(MARKETS[i]).append(": ").append(i==2?"EUR ":"USD ").append(String.format(Locale.US,"%,.2f",totals[i])).append(" • ").append(counts[i]).append(" priced rows");
            status.append("\nSync duration: ").append((android.os.SystemClock.elapsedRealtime()-started)/1000).append(" seconds");
            JSONArray prior=new JSONArray(prefs(c).getString("history","[]")),history=new JSONArray();String day=java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
            for(int i=0;i<MARKETS.length;i++)if(counts[i]>0)history.put(new JSONObject().put("day",day).put("market",MARKETS[i]).put("currency",i==2?"EUR":"USD").put("total",totals[i]).put("rows",counts[i]));
            for(int i=0;i<prior.length()&&history.length()<270;i++){JSONObject item=prior.optJSONObject(i);if(item!=null&&!day.equals(item.optString("day")))history.put(item);}
            phase("Saving deck prices and collection history");
            if(isStopped())throw new InterruptedIOException("Sync interrupted");
            if(deckPrices.length()>0)DeckMarketValuation.save(c,deckPrices);
            if(!prefs(c).edit().putString("history",history.toString()).putString("quotes",quotes.toString()).putString("status",status.toString()).commit())throw new IOException("Unable to save market snapshot");
            finish(true,deckPrices.length()+" card names priced; "+quotes.length()+" owned printings priced.");
            return Result.success();
        }catch(Exception e){android.util.Log.e("ArcaneVault","Market feed failed",e);if(isStopped())return Result.failure();String detail=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();if(retryable(e)&&getRunAttemptCount()<3){prefs(c).edit().putString("lastOutcome","Retry scheduled: "+detail).putString("lastAttempt",Instant.now().toString()).apply();return Result.retry();}finish(false,detail);return Result.failure();}finally{RUNNING.set(false);}
    }
}
