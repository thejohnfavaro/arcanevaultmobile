package com.arcanevault.mobile;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Read-only replacement estimates using the lowest cached normal paper quote per name. */
final class DeckMarketValuation {
    private static final String[] MARKETS={"tcgplayer","cardkingdom","cardmarket"};
    private static final String[] LABELS={"TCGplayer","Card Kingdom","Cardmarket"};
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("deck_market_valuation",Context.MODE_PRIVATE);}
    private static AtomicFile file(Context c){return new AtomicFile(new File(c.getFilesDir(),"deck-market-prices.json"));}
    static synchronized void save(Context c,JSONObject prices)throws Exception{
        AtomicFile f=file(c);FileOutputStream out=f.startWrite();
        try{out.write(new JSONObject().put("prices",prices).put("updatedAt",java.time.Instant.now().toString()).toString().getBytes(StandardCharsets.UTF_8));f.finishWrite(out);}
        catch(Exception e){f.failWrite(out);throw e;}
    }
    static void choose(Activity a,Runnable refresh){
        new AlertDialog.Builder(a).setTitle("Deck pricing marketplace").setSingleChoiceItems(LABELS,selected(a),(d,i)->{prefs(a).edit().putInt("market",i).apply();d.dismiss();refresh.run();}).setNegativeButton("Cancel",null).show();
    }
    private static int selected(Context c){return Math.max(0,Math.min(2,prefs(c).getInt("market",0)));}
    static synchronized PriceIndex load(Context c){int market=selected(c);try{JSONObject root=new JSONObject(new String(file(c).readFully(),StandardCharsets.UTF_8));return new PriceIndex(market,root.getJSONObject("prices"),root.optString("updatedAt"));}catch(Exception e){return new PriceIndex(market,new JSONObject(),"");}}
    static final class PriceIndex {
        final int market;final JSONObject prices;final String at;
        PriceIndex(int market,JSONObject prices,String at){this.market=market;this.prices=prices;this.at=at;}
        double unit(String name){JSONObject row=prices.optJSONObject(NativeArenaCardName.key(name));JSONObject quote=row==null?null:row.optJSONObject(MARKETS[market]);double n=quote==null?-1:quote.optDouble("value",-1);return Double.isFinite(n)&&n>0&&n<10000000?n:-1;}
        String money(double n){return (market==2?"€":"$")+String.format(Locale.US,"%,.2f",n);}
        String label(String name){double n=unit(name);return n<0?"Unpriced":money(n)+" / card";}
    }
    static final class Result {
        final PriceIndex index;int required,priced,owned,missing,pricedMissing,pricedOwned;double total,ownedValue,missingValue;
        Result(PriceIndex index){this.index=index;}
        String unitLabel(String name){return index.label(name);}
        String summary(){if(required==0)return "No paper deck cards";if(priced==0)return LABELS[index.market]+" · No cached prices. Sync market prices first.\n0 / "+required+" copies priced";
            return LABELS[index.market]+" · lowest cached nonfoil estimates\n"+(priced==required?"Deck replacement value: ":"Priced deck subtotal: ")+index.money(total)+"\nOwned subtotal: "+index.money(ownedValue)+" · "+pricedOwned+"/"+owned+" owned copies priced\nMissing purchase subtotal: "+index.money(missingValue)+" · "+pricedMissing+"/"+missing+" missing copies priced\nPricing coverage: "+priced+"/"+required+" copies"+(index.at.isEmpty()?"":"\nCache: "+index.at.substring(0,Math.min(10,index.at.length())));
        }
    }
    static Result calculate(Context c,JSONObject deck){
        PriceIndex index=load(c);Result r=new Result(index);
        if(NativeDeckFit.arenaFormat(deck.optString("format","")))return r;
        Map<String,Integer> required=new LinkedHashMap<>(),owned=new HashMap<>();
        JSONArray entries=deck.optJSONArray("entries");if(entries!=null)for(int i=0;i<entries.length();i++){JSONObject row=entries.optJSONObject(i);if(row==null)continue;String key=NativeArenaCardName.key(row.optString("name"));int n=row.optInt("qty");if(!key.isEmpty()&&n>0&&n<=999)required.merge(key,n,Integer::sum);}
        String commander=NativeArenaCardName.key(deck.optString("commander"));if(deck.optString("format").toLowerCase(Locale.ROOT).contains("commander")&&!commander.isEmpty())required.putIfAbsent(commander,1);
        try{JSONArray pool=new JSONArray(c.getSharedPreferences("arcane_vault_collections_v1",Context.MODE_PRIVATE).getString("vault_physicalCollectionV1","[]"));for(int i=0;i<pool.length();i++){JSONObject row=pool.optJSONObject(i);if(row==null)continue;String key=NativeArenaCardName.key(row.optString("name"));int n=row.optInt("qty");if(n>0&&n<=99999)owned.merge(key,n,Integer::sum);}}catch(Exception ignored){}
        for(Map.Entry<String,Integer> entry:required.entrySet()){int qty=entry.getValue(),have=Math.min(qty,owned.getOrDefault(entry.getKey(),0)),need=qty-have;r.required+=qty;r.owned+=have;r.missing+=need;double unit=index.unit(entry.getKey());if(unit<0)continue;r.priced+=qty;r.pricedMissing+=need;r.pricedOwned+=have;r.total+=unit*qty;r.ownedValue+=unit*have;r.missingValue+=unit*need;}
        return r;
    }
}
