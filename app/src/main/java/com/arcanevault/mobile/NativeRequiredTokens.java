package com.arcanevault.mobile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Offline advisory token analysis. Never changes collection or deck ownership. */
final class NativeRequiredTokens {
    private NativeRequiredTokens() {}

    static final class CardOracle {
        final String name, oracle;
        final int quantity;
        CardOracle(String name, String oracle, int quantity) {
            this.name=name; this.oracle=oracle; this.quantity=quantity;
        }
    }

    static final class Need {
        final String name, description, reason;
        final List<String> sources;
        Need(String name,String description,String reason,List<String> sources) {
            this.name=name;this.description=description;this.reason=reason;this.sources=sources;
        }
    }

    private static final Pattern CREATE=Pattern.compile(
        "\\bcreat(?:e|es)\\s+([^.;\\r\\n]{0,240}?)\\btokens?\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern QUANTITY=Pattern.compile(
        "^(?:(?:up to|that many|a number of|X plus one|one|two|three|four|five|six|seven|eight|nine|ten|a|an|X|\\d+)\\s+)+",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern CREATURE=Pattern.compile(
        "\\b((?:[A-Z][a-zA-Z'\\-]*\\s+){0,2}[A-Z][a-zA-Z'\\-]*)\\s+(?:artifact\\s+)?creature\\s*$");
    private static final Pattern KNOWN=Pattern.compile(
        "\\b(Treasure|Clue|Food|Blood|Map|Gold|Powerstone|Junk|Incubator|Role|Shard|Thopter|Servo|Myr|Saproling|Soldier|Zombie|Goblin|Elf|Spirit|Human|Beast|Construct|Phyrexian Mite)\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern STATS=Pattern.compile("\\b(\\d+/\\d+|X/X)\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern COPY_AFTER=Pattern.compile(
        "^\\s+(?:(?:that(?:'s| is)|which is)\\s+)?a\\s+copy\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern REFERENCE=Pattern.compile(
        "\\b(?:of those|of these|of that kind of)\\b",Pattern.CASE_INSENSITIVE);

    private static String withoutMyriadReminder(String oracle) {
        char[] chars=oracle.toCharArray();
        int depth=0,start=-1;
        for(int i=0;i<oracle.length();i++) {
            if(oracle.charAt(i)=='(') {
                if(depth++==0)start=i;
            } else if(oracle.charAt(i)==')' && depth>0 && --depth==0) {
                String body=oracle.substring(start+1,i).toLowerCase(Locale.ROOT);
                String before=oracle.substring(Math.max(0,start-24),start).toLowerCase(Locale.ROOT);
                boolean myriad=body.contains("for each opponent other than defending player") &&
                    (body.contains("creature with myriad attacks") ||
                     body.contains("this creature attacks") || before.contains("myriad"));
                if(myriad)for(int j=start;j<=i;j++)
                    if(!Character.isWhitespace(chars[j]))chars[j]=' ';
            }
        }
        return new String(chars);
    }

    private static String nameFor(String detail,boolean copyAfter) {
        if(copyAfter || Pattern.compile("\\b(copy|copies|duplicate)\\b",Pattern.CASE_INSENSITIVE)
                .matcher(detail).find())return "Copy token";
        Matcher creature=CREATURE.matcher(detail);
        if(creature.find()) {
            String subtype=creature.group(1).trim();
            if(!("Artifact Colorless White Blue Black Red Green Legendary Tapped")
                .contains(subtype))return subtype;
        }
        Matcher known=KNOWN.matcher(detail);
        String found=null;
        while(known.find())found=known.group(1);
        if(found!=null)return found;
        return detail.isEmpty()?"Unidentified token":
            "Unidentified: "+(detail.length()>72?detail.substring(0,72)+"…":detail);
    }

    private static final class Bucket {
        String name,detail,reason;
        final LinkedHashSet<String> sources=new LinkedHashSet<>();
        Bucket(String n,String d,String r) {name=n;detail=d;reason=r;}
    }

    static List<Need> analyze(List<CardOracle> cards) {
        if(cards==null)throw new IllegalArgumentException("Cards are required.");
        Map<String,Bucket> buckets=new LinkedHashMap<>();
        for(CardOracle card:cards) {
            if(card==null||card.quantity<=0||card.name==null||card.name.trim().isEmpty()||
               card.oracle==null||card.oracle.trim().isEmpty())continue;
            String oracle=withoutMyriadReminder(card.oracle);
            Matcher match=CREATE.matcher(oracle);
            boolean hasAntecedent=false;
            while(match.find()) {
                String detail=QUANTITY.matcher(match.group(1).trim()).replaceFirst("")
                    .replaceAll("\\s+"," ").trim();
                if(hasAntecedent && REFERENCE.matcher(detail).find())continue;
                String continuation=oracle.substring(match.end(),
                    Math.min(oracle.length(),match.end()+100));
                boolean copyAfter=COPY_AFTER.matcher(continuation).find();
                String name=nameFor(detail,copyAfter);
                boolean unidentified=name.startsWith("Unidentified");
                if(!unidentified && !name.equals("Copy token"))hasAntecedent=true;
                Matcher stats=STATS.matcher(detail);
                String pt=stats.find()?stats.group(1):"";
                String key=(name+"|"+pt+"|"+detail).toLowerCase(Locale.ROOT);
                String reason=name.equals("Copy token")?
                    "Copies another object; no single token design represents every possible copy.":
                    REFERENCE.matcher(detail).find()?
                    "This effect refers to tokens from another instruction; inspect the creating card to identify them.":
                    unidentified?
                    "The token type is not specified in this instruction; inspect the creating card.":
                    detail.toLowerCase(Locale.ROOT).contains("chosen") ||
                    detail.toLowerCase(Locale.ROOT).contains("where")?
                    "Token characteristics may depend on a choice or the game state.":"";
                Bucket bucket=buckets.get(key);
                if(bucket==null) {
                    bucket=new Bucket(name,detail.isEmpty()?"Token":detail,reason);
                    buckets.put(key,bucket);
                }
                bucket.sources.add(card.name.trim());
            }
        }
        List<Need> result=new ArrayList<>();
        for(Bucket bucket:buckets.values()) {
            List<String> sources=new ArrayList<>(bucket.sources);
            Collections.sort(sources,String.CASE_INSENSITIVE_ORDER);
            result.add(new Need(bucket.name,bucket.detail,bucket.reason,sources));
        }
        result.sort((a,b)->{
            int value=a.name.compareToIgnoreCase(b.name);
            return value==0?a.description.compareToIgnoreCase(b.description):value;
        });
        return result;
    }
}
