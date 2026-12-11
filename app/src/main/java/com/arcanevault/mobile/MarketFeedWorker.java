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
    static void enqueue(Context c){WorkManager.getInstance(c).enqueueUniqueWork("mtgjson-market",ExistingWorkPolicy.KEEP,
        new OneTimeWorkRequest.Builder(MarketFeedWorker.class).setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build());}
    static void schedule(Context c){
        WorkManager wm=WorkManager.getInstance(c);
        if(!prefs(c).getBoolean("automatic",true)){wm.cancelUniqueWork("mtgjson-market-auto");return;}
        boolean wifi=c.getSharedPreferences("scryfall_background",Context.MODE_PRIVATE).getBoolean("wifi",true);
        wm.enqueueUniquePeriodicWork("mtgjson-market-auto",ExistingPeriodicWorkPolicy.UPDATE,
            new PeriodicWorkRequest.Builder(MarketFeedWorker.class,24,TimeUnit.HOURS).setInitialDelay(2,TimeUnit.HOURS)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(wifi?NetworkType.UNMETERED:NetworkType.CONNECTED).build()).build());
    }
    static void settings(Activity a){new AlertDialog.Builder(a).setTitle("Marketplace pricing").setMessage("Daily market price updates use the background network preference. Scryfall remains the collection valuation source.")
        .setPositiveButton(prefs(a).getBoolean("automatic",true)?"Disable automatic":"Enable automatic",(d,w)->{prefs(a).edit().putBoolean("automatic",!prefs(a).getBoolean("automatic",true)).apply();schedule(a);})
        .setNeutralButton("History",(d,w)->history(a)).setNegativeButton("Close",null).show();}
    static void history(Activity a){try{JSONArray rows=new JSONArray(prefs(a).getString("history","[]"));String[] labels=new String[rows.length()];for(int i=0;i<rows.length();i++){JSONObject row=rows.getJSONObject(i);labels[i]=row.optString("day")+" • "+row.optString("market")+" "+row.optString("currency")+" "+String.format(Locale.US,"%,.2f",row.optDouble("total"))+" • "+row.optInt("rows")+" priced rows";}new AlertDialog.Builder(a).setTitle("Marketplace valuation history").setItems(labels,null).setPositiveButton("Close",null).show();}catch(Exception ignored){}}
    static String detail(Context c,String id){try{JSONObject row=new JSONObject(prefs(c).getString("quotes","{}")).optJSONObject(id.toLowerCase(Locale.ROOT));if(row==null)return "Market prices unavailable for this printing";StringBuilder b=new StringBuilder();for(int i=0;i<MARKETS.length;i++){JSONObject market=row.optJSONObject(MARKETS[i]);if(market==null)continue;for(String finish:FINISHES){JSONObject q=market.optJSONObject(finish);if(q==null)continue;if(b.length()>0)b.append("\n");b.append(MARKETS[i]).append(" · ").append(finish).append(": ").append(i==2?"EUR ":"USD ").append(String.format(Locale.US,"%.2f",q.optDouble("value"))).append(" · ").append(q.optString("date"));}}return b.length()==0?"No market quotes available":b.toString();}catch(Exception e){return "Market prices unavailable";}}
    static void show(Activity a){new AlertDialog.Builder(a).setTitle("MTGJSON market prices").setMessage(summary(a))
        .setPositiveButton("Sync now",(d,w)->enqueue(a)).setNegativeButton("Close",null).show();}
    private interface Entry {void accept(String id,JSONObject row)throws Exception;}
    private void stream(String file,Entry callback)throws Exception{
        HttpURLConnection conn=(HttpURLConnection)new URL(BASE+file+".json.gz").openConnection();
        conn.setConnectTimeout(20000);conn.setReadTimeout(60000);conn.setRequestProperty("User-Agent","ArcaneVault/2.1 market feed");
        try{
            if(conn.getResponseCode()!=200)throw new IOException("MTGJSON HTTP "+conn.getResponseCode());
            try(JsonReader r=new JsonReader(new InputStreamReader(new GZIPInputStream(conn.getInputStream()),StandardCharsets.UTF_8))){
                r.beginObject();boolean found=false;
                while(r.hasNext()){
                    if(!r.nextName().equals("data")){r.skipValue();continue;}
                    found=true;r.beginObject();
                    while(r.hasNext()){if(isStopped())throw new InterruptedIOException();String id=r.nextName();callback.accept(id,object(r));}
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
    @Override public Result doWork(){
        Context c=getApplicationContext();
        if(!RUNNING.compareAndSet(false,true))return Result.retry();
        long started=android.os.SystemClock.elapsedRealtime();
        try{
            JSONArray inventory=new JSONArray(c.getSharedPreferences("arcane_vault_collections_v1",Context.MODE_PRIVATE).getString("vault_physicalCollectionV1","[]"));
            Map<String,List<JSONObject>> owned=new HashMap<>();
            for(int i=0;i<inventory.length();i++){JSONObject row=inventory.optJSONObject(i);if(row==null||row.optInt("qty")<=0)continue;String id=row.optString("scryfallId").trim().toLowerCase(Locale.ROOT);if(id.matches("[0-9a-f-]{36}"))owned.computeIfAbsent(id,k->new ArrayList<>()).add(row);}
            Map<String,String> catalogNames=CatalogStore.shared(c).marketPrintingNames();
            Set<String> wanted=new HashSet<>(owned.keySet());wanted.addAll(catalogNames.keySet());
            if(wanted.isEmpty()){prefs(c).edit().putString("status","Sync the local catalog first").apply();return Result.success();}
            JSONObject cached=new JSONObject(prefs(c).getString("mapping","{}"));Set<String> missing=new HashSet<>(wanted);Map<String,String> mapping=new HashMap<>();
            for(String id:wanted){String uuid=cached.optString(id);if(!uuid.isEmpty()){mapping.put(uuid,id);missing.remove(id);}}
            if(!missing.isEmpty())stream("AllIdentifiers",(uuid,row)->{JSONObject ids=row.optJSONObject("identifiers");if(ids==null)return;String id=ids.optString("scryfallId").toLowerCase(Locale.ROOT);if(missing.contains(id)){String prior=cached.optString(id);if(prior.isEmpty())cached.put(id,uuid);else if(!prior.equals(uuid))cached.put(id,"AMBIGUOUS");}});
            mapping.clear();for(String id:wanted){String uuid=cached.optString(id);if(uuid.matches("[0-9a-f-]{36}"))mapping.put(uuid,id);}
            JSONObject quotes=new JSONObject();JSONObject deckPrices=new JSONObject();double[] totals=new double[3];int[] counts=new int[3];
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
            if(deckPrices.length()>0)DeckMarketValuation.save(c,deckPrices);
            if(!prefs(c).edit().putString("history",history.toString()).putString("mapping",cached.toString()).putString("quotes",quotes.toString()).putString("status",status.toString()).commit())throw new IOException("Unable to save market snapshot");
            return Result.success();
        }catch(Exception e){android.util.Log.e("ArcaneVault","Market feed failed",e);return Result.failure();}finally{RUNNING.set(false);}
    }
}
