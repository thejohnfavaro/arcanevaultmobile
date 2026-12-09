package com.arcanevault.mobile;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Bounded, durable results of catalog checks. No ownership or quote data. */
final class SyncHistory {
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("catalog_sync_history",Context.MODE_PRIVATE);}
    private static JSONArray read(Context c){
        try{return new JSONArray(prefs(c).getString("entries","[]"));}catch(Exception ignored){return new JSONArray();}
    }
    static synchronized void record(Context c,String result,String detail){
        try{
            JSONArray previous=read(c),next=new JSONArray();
            next.put(new JSONObject().put("at",Instant.now().toString()).put("result",result)
                .put("detail",detail==null?"":detail.substring(0,Math.min(500,detail.length()))));
            for(int i=0;i<Math.min(49,previous.length());i++)next.put(previous.get(i));
            prefs(c).edit().putString("entries",next.toString()).commit();
        }catch(Exception ignored){}
    }
    private static String format(JSONObject entry){
        if(entry==null)return "No background checks recorded yet";
        String at=entry.optString("at");
        try{at=DateTimeFormatter.ofPattern("MMM d, h:mm a").withZone(ZoneId.systemDefault()).format(Instant.parse(at));}catch(Exception ignored){}
        return entry.optString("result")+" · "+at+"\n"+entry.optString("detail");
    }
    static String summary(Context c){return format(read(c).optJSONObject(0));}
    static void show(Activity a){
        JSONArray history=read(a);String[] entries=new String[history.length()];
        for(int i=0;i<entries.length;i++)entries[i]=format(history.optJSONObject(i));
        AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle("Scryfall sync history").setPositiveButton("Close",null);
        if(entries.length==0)dialog.setMessage("No background checks recorded yet.");else dialog.setItems(entries,null);
        dialog.show();
    }
}
