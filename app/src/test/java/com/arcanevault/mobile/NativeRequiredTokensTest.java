package com.arcanevault.mobile;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class NativeRequiredTokensTest {
    private static NativeRequiredTokens.CardOracle card(String name,String oracle){
        return new NativeRequiredTokens.CardOracle(name,oracle,1);
    }

    @Test public void namedTokensDeduplicateAcrossProducers(){
        List<NativeRequiredTokens.Need> result=NativeRequiredTokens.analyze(Arrays.asList(
            card("Borg Producer","Create two 1/1 colorless Borg artifact creature tokens."),
            card("Another Borg Producer","Create a 1/1 colorless Borg artifact creature token."),
            card("Bigger Borg","Create a 4/4 colorless Borg artifact creature token."),
            card("Thopter Maker","Create a 1/1 colorless Thopter artifact creature token with flying."),
            card("Treasure Maker","Create a Treasure token."),
            card("Unused","Create a Food token.") // quantity test below
        ));
        assertEquals(2,result.stream().filter(x->x.name.equals("Borg")).count());
        assertEquals(2,result.stream().filter(x->x.name.equals("Borg") &&
            x.description.contains("1/1")).findFirst().get().sources.size());
        assertTrue(result.stream().anyMatch(x->x.name.equals("Thopter")));
        assertTrue(result.stream().anyMatch(x->x.name.equals("Treasure")));
    }

    @Test public void myriadCopiesExcludedButIndependentCreationRemains(){
        String reminder="Myriad (Whenever this creature attacks, for each opponent other than defending player, you may create a token that's a copy of this creature that's tapped and attacking that player. Exile the tokens at end of combat.)";
        List<NativeRequiredTokens.Need> result=NativeRequiredTokens.analyze(Arrays.asList(
            card("Squadron",reminder),
            card("Extra",reminder+"\nCreate a Treasure token."),
            card("Mirror","Create a token that's a copy of target creature.")
        ));
        assertEquals(2,result.size());
        assertTrue(result.stream().anyMatch(x->x.name.equals("Treasure")));
        assertTrue(result.stream().anyMatch(x->x.name.equals("Copy token") &&
            x.reason.contains("Copies another object")));
    }

    @Test public void referencedTokensReusedAndUnknownsExplained(){
        List<NativeRequiredTokens.Need> result=NativeRequiredTokens.analyze(Arrays.asList(
            card("Conquest Mission","Create a 1/1 colorless Borg artifact creature token. Create two of those tokens instead."),
            card("Unknown Source","Create a token.")
        ));
        assertEquals(2,result.size());
        assertEquals(1,result.stream().filter(x->x.name.equals("Borg")).count());
        assertTrue(result.stream().anyMatch(x->x.name.startsWith("Unidentified") &&
            x.reason.contains("not specified")));
    }

    @Test public void tokenNotesPreservedThroughDeckRevision() throws Exception {
        org.json.JSONObject original=new org.json.JSONObject()
            .put("id","test-deck")
            .put("name","Borg")
            .put("commander","The Borg Queen")
            .put("requiredTokenNotes","Borg x8\nTreasure x3")
            .put("entries",new org.json.JSONArray().put(
                new org.json.JSONObject().put("name","Sol Ring").put("qty",1)));
        org.json.JSONObject revised=NativeDeckDraft.revised(
            original,"Borg Updated","1 Sol Ring");
        assertEquals("Borg x8\nTreasure x3",revised.getString("requiredTokenNotes"));
        assertEquals(1,revised.getJSONArray("entries").length());
        assertEquals("Borg",original.getString("name"));
    }

    @Test public void ignoresZeroQuantityAndEmptyDeck(){
        assertTrue(NativeRequiredTokens.analyze(Collections.emptyList()).isEmpty());
        assertTrue(NativeRequiredTokens.analyze(Collections.singletonList(
            new NativeRequiredTokens.CardOracle("Zero","Create a Food token.",0))).isEmpty());
    }
}
