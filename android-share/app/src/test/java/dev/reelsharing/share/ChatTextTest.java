package dev.reelsharing.share;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public final class ChatTextTest {
    private static String cut(ChatText.Styled s, ChatText.Span span) {
        return s.text.substring(span.start, span.end);
    }

    @Test public void citationsBecomeLinksToTheirSave() {
        ChatText.Styled s = ChatText.style("Sunny hides his flaw [1]. Both agree [1, 3].");
        assertEquals("Sunny hides his flaw [1]. Both agree [1, 3].", s.text.toString());
        assertEquals(3, s.spans.size());
        assertEquals(Arrays.asList("1", "1", "3"),
                Arrays.asList(cut(s, s.spans.get(0)), cut(s, s.spans.get(1)), cut(s, s.spans.get(2))));
        assertEquals(3, s.spans.get(2).value);
    }

    @Test public void listsBoldHeadingsAndTables() {
        ChatText.Styled s = ChatText.style("## Techniques\n- **Grid reveal**: tiles fade in\n* Parallax\n| Name | Use |\n|---|---|\n| Blur | Depth |");
        assertEquals("Techniques\n•  Grid reveal: tiles fade in\n•  Parallax\nName  ·  Use\nBlur  ·  Depth", s.text.toString());
        assertEquals("Grid reveal", cut(s, s.spans.get(1)));
        assertEquals("Techniques", cut(s, s.spans.get(0)));
    }

    @Test public void labelsStandOnTheirOwnLine() {
        ChatText.Styled s = ChatText.style("It names three techniques.\n**Not in the reel:** Parallax moves layers at different speeds.");
        assertEquals("It names three techniques.\nNot in the reel\nParallax moves layers at different speeds.", s.text.toString());
        assertEquals(ChatText.LABEL, s.spans.get(0).kind);
        assertEquals("Not in the reel", cut(s, s.spans.get(0)));
        assertEquals(ChatText.LABEL, ChatText.style("Not in your saves:\nParis.").spans.get(0).kind);
    }

    @Test public void singleStarsGoAwayOnlyAroundWords() {
        assertEquals("All 23 are open.", ChatText.style("*All 23 are open.*").text.toString());
        assertEquals("•  Read it now", ChatText.style("* Read *it* now").text.toString());
        for (String same : new String[]{"2*3*4", "5 * 3 * 2", "a* b*", "*"}) assertEquals(same, ChatText.style(same).text.toString());
        ChatText.Styled bold = ChatText.style("**Grid** and *flow*");
        assertEquals("Grid and flow", bold.text.toString());
        assertEquals("Grid", cut(bold, bold.spans.get(0)));
    }

    @Test public void oddTextNeverBreaks() {
        for (String odd : new String[]{"", "\n\n", "**", "[99999999999]", "|", "||", "- ", "# ", "[1", "`", "**a", "|---|"}) {
            ChatText.Styled s = ChatText.style(odd);
            for (ChatText.Span span : s.spans) assertTrue(odd, span.end <= s.text.length());
        }
    }

    @Test public void halfWrittenReferencesAreHidden() {
        assertEquals("He lies", ChatText.live("He lies [S2]"));
        assertEquals("He lies", ChatText.live("He lies [S2, S"));
        assertEquals("He lies", ChatText.live("He lies ["));
        assertEquals("He lies. Then", ChatText.live("He lies [S2]. Then"));
        assertEquals("a [note] stays", ChatText.live("a [note] stays"));
    }

    @Test public void readsTheEventStream() {
        assertEquals("Hi", ChatText.event("data: {\"type\":\"text\",\"delta\":\"Hi\"}").optString("delta"));
        assertNull(ChatText.event(""));
        assertNull(ChatText.event(": keep-alive"));
        assertNull(ChatText.event("data: {half"));
    }

    @Test public void modelNamesAreOfferedWhileTyping() {
        assertEquals("", ChatText.mention("@"));
        assertEquals("ha", ChatText.mention("@Ha"));
        assertNull(ChatText.mention("@haiku "));
        assertNull(ChatText.mention("@haiku who"));
        assertNull(ChatText.mention("mail me @ home"));
    }

    @Test public void searchWithoutAiUsesTheWordsThatMatter() {
        List<String> words = ChatText.words("What are the flaws in the Shadow Slave reel?");
        assertEquals(Arrays.asList("flaw", "shadow", "slave"), words);
        assertEquals(2, ChatText.score("shadow slave explained", words));
        assertEquals(Arrays.asList("शतरंज", "वाला"), ChatText.words("शतरंज वाला?"));
        assertEquals(Collections.emptyList(), ChatText.words("show me all the reels"));
    }

    @Test public void money() {
        assertEquals("$0", ChatText.money(0));
        assertEquals("less than 1¢", ChatText.money(0.0004));
        assertEquals("$0.12", ChatText.money(0.123));
        assertEquals("$1", ChatText.money(1));
        assertEquals("$0.50", ChatText.money(0.5));
    }
}
