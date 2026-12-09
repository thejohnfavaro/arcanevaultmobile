package com.arcanevault.mobile;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import androidx.work.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Native exact-printing quote cache and background valuation. Never mutates inventory. */
public final class NativePriceWorker extends Worker {
    private static final String AUTO="native-price-auto", MANUAL="native-price-manual";
    private static final Object CACHE_LOCK=new Object();
    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING=new java.util.concurrent.atomic.AtomicBoolean();
    private static final String UUID="[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    public NativePriceWorker(Context c,WorkerParameters p){super(c,p);}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("native_price_cache_v1",Context.MODE_PRIVATE);}
    private static SharedPreferences inventory(Context c){return c.getSharedPreferences("arcane_vault_collections_v1",Context.MODE_PRIVATE);}
    static String readCache(Context c){synchronized(CACHE_LOCK){return prefs(c).getString("cache","{\"quotes\":{},\"updatedAt\":\"\"}");}}
    private static long time(String s){try{return Instant.parse(s).toEpochMilli();}catch(Exception e){return 0;}}
    static boolean mergeCache(Context c,String json){
        if(json==null||json.length()>16_000_000)return false;
        synchronized(CACHE_LOCK){try{
            JSONObject old=new JSONObject(readCache(c)),incoming=new JSONObject(json);
            JSONObject quotes=old.optJSONObject("quotes"),next=incoming.optJSONObject("quotes");
            if(quotes==null||next==null)return false;
            Iterator<String> keys=next.keys();
            while(keys.hasNext()){
                String key=keys.next();JSONObject q=next.optJSONObject(key),prior=quotes.optJSONObject(key);
                if(q==null||!valid(q.optDouble("usd",Double.NaN)))continue;
                if(prior==null||time(q.optString("at"))>=time(prior.optString("at")))quotes.put(key,q);
            }
            String at=incoming.optString("updatedAt"),previous=old.optString("updatedAt");
            if(time(at)<time(previous))at=previous;
            return prefs(c).edit().putString("cache",new JSONObject().put("quotes",quotes).put("updatedAt",at).toString()).commit();
        }catch(Exception e){return false;}}
    }
    private static boolean valid(double n){return Double.isFinite(n)&&n>0&&n<10000000;}
    private static String norm(JSONObject c,String k){return c.optString(k,"").trim().toLowerCase(Locale.ROOT);}
    private static String finish(JSONObject c){String f=norm(c,"finish");return f.isEmpty()?"nonfoil":f;}
    private static String legacy(JSONObject c){return String.join("|",norm(c,"name"),norm(c,"set"),norm(c,"number"),finish(c),norm(c,"language"),norm(c,"condition"),norm(c,"location"));}
    private static String key(JSONObject c){return legacy(c)+"|"+norm(c,"scryfallId");}
    private static String identity(JSONObject c){String id=norm(c,"scryfallId"),set=norm(c,"set"),num=norm(c,"number");return id.matches(UUID)?id:set.matches("[a-z0-9]{2,8}")&&!num.isEmpty()?set+"|"+num:"";}
    private static Constraints constraints(Context c,boolean automatic){
        boolean wifi=c.getSharedPreferences("scryfall_background",Context.MODE_PRIVATE).getBoolean("wifi",true);
        return new Constraints.Builder().setRequiredNetworkType(automatic&&wifi?NetworkType.UNMETERED:NetworkType.CONNECTED).build();
    }
    static void schedule(Context c){
        WorkManager wm=WorkManager.getInstance(c);
        if(!prefs(c).getBoolean("automatic",true)){wm.cancelUniqueWork(AUTO);return;}
        wm.enqueueUniquePeriodicWork(AUTO,ExistingPeriodicWorkPolicy.UPDATE,
            new PeriodicWorkRequest.Builder(NativePriceWorker.class,24,TimeUnit.HOURS)
                .setInitialDelay(1,TimeUnit.HOURS).setConstraints(constraints(c,true))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.MINUTES).build());
    }
    static void enqueue(Context c){
        WorkManager.getInstance(c).enqueueUniqueWork(MANUAL,ExistingWorkPolicy.KEEP,
            new OneTimeWorkRequest.Builder(NativePriceWorker.class).setConstraints(constraints(c,false))
                .setInputData(new Data.Builder().putBoolean("force",true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.MINUTES).build());
    }
    static String summary(Context c){return prefs(c).getString("status","No native price refresh recorded");}
    static void settings(Activity a){
        new AlertDialog.Builder(a).setTitle("Background collection pricing")
            .setMessage("Daily exact-printing USD quotes. Automatic jobs use the Scryfall network preference.")
            .setPositiveButton(prefs(a).getBoolean("automatic",true)?"Disable automatic":"Enable automatic",(d,w)->{
                prefs(a).edit().putBoolean("automatic",!prefs(a).getBoolean("automatic",true)).apply();schedule(a);
            }).setNeutralButton("Refresh now",(d,w)->enqueue(a)).setNegativeButton("Close",null).show();
    }
    private static JSONArray fetch(JSONArray ids)throws Exception{
        synchronized(MainActivity.scryfallRequestGate){
            long now=android.os.SystemClock.elapsedRealtime();
            if(now<MainActivity.scryfallCooldownUntil)throw new IOException("Scryfall cooldown active");
            long wait=700-(now-MainActivity.scryfallLastRequestAt);if(wait>0)Thread.sleep(wait);
            MainActivity.scryfallLastRequestAt=android.os.SystemClock.elapsedRealtime();
            HttpURLConnection c=(HttpURLConnection)new URL("https://api.scryfall.com/cards/collection").openConnection();
            try{
                c.setRequestMethod("POST");c.setDoOutput(true);c.setConnectTimeout(12000);c.setReadTimeout(25000);
                c.setRequestProperty("User-Agent","ArcaneVaultAndroid/2.1 (personal collection manager)");
                c.setRequestProperty("Accept","application/json");c.setRequestProperty("Content-Type","application/json");
                try(OutputStream out=c.getOutputStream()){out.write(new JSONObject().put("identifiers",ids).toString().getBytes(StandardCharsets.UTF_8));}
                int status=c.getResponseCode();
                if(status!=200){
                    if(status==429||status==403){long seconds=300;try{seconds=Math.max(300,Long.parseLong(c.getHeaderField("Retry-After")));}catch(Exception ignored){}MainActivity.scryfallCooldownUntil=android.os.SystemClock.elapsedRealtime()+Math.min(86400,seconds)*1000;}
                    throw new IOException("Scryfall HTTP "+status);
                }
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                try(InputStream in=c.getInputStream()){byte[] buf=new byte[8192];int count;while((count=in.read(buf))!=-1){if(out.size()+count>5_000_000)throw new IOException("Quote response too large");out.write(buf,0,count);}}
                return new JSONObject(out.toString("UTF-8")).getJSONArray("data");
            }finally{c.disconnect();}
        }
    }
    @Override public Result doWork(){
        Context c=getApplicationContext();
        if(CatalogSyncWorker.RUNNING.get()||!RUNNING.compareAndSet(false,true))return Result.retry();
        try{
            String raw=inventory(c).getString("vault_physicalCollectionV1",null);
            if(raw==null)return Result.success();
            JSONArray rows=new JSONArray(raw);
            JSONObject cache=new JSONObject(readCache(c)),quotes=cache.getJSONObject("quotes");
            LinkedHashMap<String,List<JSONObject>> groups=new LinkedHashMap<>();
            boolean force=getInputData().getBoolean("force",false);
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);if(row==null||row.optInt("qty")<=0)continue;
                String id=identity(row);if(id.isEmpty())continue;
                JSONObject q=quotes.optJSONObject(key(row));
                if(!force&&q!=null&&System.currentTimeMillis()-time(q.optString("at"))<20*3600000L)continue;
                groups.computeIfAbsent(id,k->new ArrayList<>()).add(row);
            }
            ArrayList<String> ids=new ArrayList<>(groups.keySet());
            for(int i=0;i<ids.size();i+=75){
                if(isStopped())return Result.failure();
                JSONArray request=new JSONArray();Set<String> batch=new HashSet<>();
                for(int j=i;j<Math.min(i+75,ids.size());j++){String id=ids.get(j);batch.add(id);String[] parts=id.split("\\|",2);request.put(parts.length==1?new JSONObject().put("id",id):new JSONObject().put("set",parts[0]).put("collector_number",parts[1]));}
                JSONArray response=fetch(request);JSONObject fresh=new JSONObject();String at=Instant.now().toString();
                for(int j=0;j<response.length();j++){
                    JSONObject card=response.optJSONObject(j);if(card==null||card.optBoolean("digital"))continue;
                    JSONArray games=card.optJSONArray("games");boolean paper=false;if(games!=null)for(int g=0;g<games.length();g++)paper|="paper".equals(games.optString(g));if(!paper)continue;
                    JSONObject prices=card.optJSONObject("prices");if(prices==null)continue;
                    for(String id:new String[]{norm(card,"id"),norm(card,"set")+"|"+norm(card,"collector_number")}){
                        if(!batch.contains(id))continue;
                        for(JSONObject row:groups.get(id)){
                            String f=finish(row);if(!f.equals("foil")&&!f.equals("etched")&&!f.equals("nonfoil"))continue;
                            double value=prices.optDouble(f.equals("foil")?"usd_foil":f.equals("etched")?"usd_etched":"usd",Double.NaN);
                            if(valid(value))fresh.put(key(row),new JSONObject().put("usd",value).put("at",at));
                        }
                    }
                }
                if(fresh.length()>0&&!mergeCache(c,new JSONObject().put("quotes",fresh).put("updatedAt",at).toString()))throw new IOException("Could not save price cache");
            }
            String latest=inventory(c).getString("vault_physicalCollectionV1",null);
            if(latest!=null)publish(c,new JSONArray(latest),new JSONObject(readCache(c)));
            prefs(c).edit().putString("status","Last checked "+Instant.now().toString()).apply();
            return Result.success();
        }catch(Exception e){
            prefs(c).edit().putString("status","Price refresh paused: "+e.getMessage()).apply();
            return getRunAttemptCount()<2?Result.retry():Result.failure();
        }finally{RUNNING.set(false);}
    }
    static void publish(Context c,JSONArray rows,JSONObject cache)throws Exception{
        JSONObject quotes=cache.getJSONObject("quotes");String at=cache.optString("updatedAt");
        double value=0;int priced=0,total=0;long copies=0;
        Map<String,JSONObject> sets=new TreeMap<>();ArrayList<JSONObject> ranked=new ArrayList<>();JSONArray missing=new JSONArray();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);if(row==null||norm(row,"name").isEmpty())continue;
            int qty=row.optInt("qty");if(qty<=0||qty>99999)continue;total++;copies+=qty;
            String code=norm(row,"set");JSONObject set=null;
            if(code.matches("[a-z0-9]{2,12}")){set=sets.get(code);if(set==null){set=new JSONObject().put("code",code).put("value",0).put("pricedRows",0).put("totalRows",0);sets.put(code,set);}set.put("totalRows",set.optInt("totalRows")+1);}
            JSONObject quote=quotes.optJSONObject(key(row));if(quote==null)quote=quotes.optJSONObject(legacy(row));
            double unit=quote==null?Double.NaN:quote.optDouble("usd",Double.NaN);
            if(valid(unit)){double amount=unit*qty;value+=amount;priced++;if(set!=null)set.put("value",set.optDouble("value")+amount).put("pricedRows",set.optInt("pricedRows")+1);
                ranked.add(new JSONObject().put("name",row.optString("name")).put("set",code).put("finish",finish(row)).put("value",amount));
            }else if(missing.length()<50)missing.put(row.optString("name")+" · "+code+" #"+row.optString("number")+" · no verified price quote");
        }
        if(total>0&&priced==0&&quotes.length()==0)return; // Preserve the existing valuation until migration/first valid quotes.
        ranked.sort((a,b)->Double.compare(b.optDouble("value"),a.optDouble("value")));JSONArray top=new JSONArray();for(int i=0;i<Math.min(50,ranked.size());i++)top.put(ranked.get(i));
        JSONArray setRows=new JSONArray();for(JSONObject set:sets.values())setRows.put(set);
        boolean hasQuotes=quotes.length()>0;
        VaultSetValues.save(c,new JSONObject().put("sets",setRows).put("updatedAt",at).put("hasQuotes",hasQuotes).toString());
        VaultCollectionInsights.save(c,new JSONObject().put("top",top).put("unpriced",missing).put("pricedRows",priced).put("totalRows",total).toString());
        VaultWidgets.saveValueSnapshot(c,new JSONObject().put("value",value).put("pricedRows",priced).put("totalRows",total).put("totalCopies",copies).put("hasQuotes",hasQuotes).put("updatedAt",at).toString());
    }
}
