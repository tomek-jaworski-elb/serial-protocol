package com.jaworski.serialprotocol.controller.web;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jaworski.serialprotocol.dto.Models;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The tracks page: a missing script or stylesheet is a 404 the server never sees, so the test
 * checks every asset the rendered page asks for.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class TracksPageTest {

    /** Every {@code src} the rendered page asks the browser to load. */
    private static final Pattern SCRIPT_SRC = Pattern.compile("<script[^>]*\\ssrc=\"([^\"]+)\"");

    /** Every stylesheet it asks for, matched the same way. */
    private static final Pattern STYLESHEET_HREF =
            Pattern.compile("<link[^>]*rel=\"stylesheet\"[^>]*href=\"([^\"]+)\"|<link[^>]*href=\"([^\"]+)\"[^>]*rel=\"stylesheet\"");

    private static final RequestPostProcessor SIGNED_IN = httpBasic("user", "user");

    @Autowired
    private MockMvc mockMvc;

    private String tracksHtml;

    private String tracksHtml() throws Exception {
        if (tracksHtml == null) {
            tracksHtml = mockMvc.perform(get("/tracks").with(SIGNED_IN))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
        }
        return tracksHtml;
    }

    /**
     * Every asset the page references has to exist: this page once asked for two scripts that had
     * never been committed, and the inline script died on the first thing it touched from them.
     */
    @Test
    void everyAssetThePageAsksForExists() throws Exception {
        String html = tracksHtml();
        Set<String> assets = new LinkedHashSet<>(MarkupSupport.allMatches(SCRIPT_SRC, html));
        assets.addAll(MarkupSupport.allMatches(STYLESHEET_HREF, html));

        assertThat(assets).as("the page must load something").isNotEmpty();
        for (String asset : assets) {
            if (asset.startsWith("http://") || asset.startsWith("https://") || asset.startsWith("data:")) {
                continue;
            }
            assertThat(MarkupSupport.staticAssetExists(asset))
                    .as("%s is referenced by /tracks but is not in static/", asset)
                    .isTrue();
        }
    }

    /** The desktop bar and the mobile bar each list Tracks right after Chart; on /tracks it is the active one. */
    @Test
    void theMenuLinksToTracksRightAfterChartInBothVariants() throws Exception {
        Pattern pair = Pattern.compile("href=\"/chart\"[^>]*>Chart</a>\\s*<a[^>]*href=\"/tracks\"[^>]*>Tracks</a>");
        String home = mockMvc.perform(get("/").with(SIGNED_IN)).andReturn().getResponse().getContentAsString();
        assertThat(pair.matcher(home).results().count()).as("desktop and mobile variants").isEqualTo(2);
        assertThat(Pattern.compile("class=\"fb-link active\"[^>]*href=\"/tracks\"").matcher(tracksHtml()).results().count())
                .as("Tracks is active on its own page, in both variants").isEqualTo(2);
    }

    /** One checkbox row per ship, from Models: id, name and colour, none ticked. */
    @Test
    void everyShipIsRenderedFromModelsWithItsColour() throws Exception {
        String html = tracksHtml();
        for (Models ship : Models.values()) {
            assertThat(html).contains("name=\"ship\" value=\"" + ship.getId() + "\"")
                    .contains("--ship-color: " + ship.getColor())
                    .contains(">" + ship.getName() + "<")
                    .contains("data-ship-note=\"" + ship.getId() + "\"");
        }
        assertThat(html).doesNotContain("checked=\"checked\" name=\"ship\"");
    }

    /** The help dialog, its opener and the driven buttons' keys (the script turns them into aria-keyshortcuts). */
    @Test
    void theKeyboardShortcutsDialogAndTheKeysOfTheDrivenButtonsArePresent() throws Exception {
        String html = tracksHtml();
        assertThat(html).contains("id=\"shortcutsDialog\"", "id=\"shortcutsBtn\"", "id=\"shortcutsOn\"");
        assertThat(html).containsPattern("id=\"playBtn\"[^>]*data-keys=\"Space K\"")
                .containsPattern("id=\"printFrameBtn\"[^>]*data-keys=\"F\"");
    }

    /** A hidden, unnamed field per ship (it is never submitted), tied to the ship's checkbox. */
    @Test
    void everyShipHasAHiddenCaptainFieldAndThePrintFormCarriesTheCaptains() throws Exception {
        String html = tracksHtml();
        for (Models ship : Models.values()) {
            assertThat(html).containsPattern("aria-controls=\"captain-" + ship.getId() + "\"[^>]*aria-expanded=\"false\"")
                    .containsPattern("<input[^>]*id=\"captain-" + ship.getId() + "\"[^>]*aria-label=\"Captain of "
                            + Pattern.quote(ship.getName()) + "\"[^>]*maxlength=\"120\"");
        }
        assertThat(html).doesNotContainPattern("<input[^>]*id=\"captain-[^>]*name=")
                .containsPattern("<input[^>]*\\shidden[^>]*id=\"captain-1\"")
                .contains("<input type=\"hidden\" name=\"captains\">");
    }

    @Test
    void theFormControlsArePresent() throws Exception {
        String html = tracksHtml();
        assertThat(html).contains("id=\"fromInput\"", "id=\"toInput\"", "id=\"rangeError\"", "id=\"tracksMessage\"",
                "id=\"refreshBtn\"", "id=\"clearBtn\"", "id=\"printBtn\"",
                "id=\"periodSlider\"", "id=\"showSilhouettes\"", "id=\"timeLabels\"", "id=\"gapInput\"",
                "id=\"printFrameBtn\"", "id=\"konvaContainer\"",
                "id=\"zoomInBtn\"", "id=\"drawHint\"", "id=\"i-printer\"", "aria-label=\"Zoom in\"", "id=\"zoomOutBtn\"", "id=\"zoomResetBtn\"", "id=\"scaleBarLine\"",
                "id=\"playBtn\"", "id=\"stopBtn\"", "id=\"resetBtn\"", "id=\"speedSlider\"", "id=\"replayScrubber\"");
    }

    /** The page needs the zone, the gap and the server's clock at render time. */
    @Test
    void theModelAttributesAreRendered() throws Exception {
        String html = tracksHtml();
        assertThat(html).contains("Times in <span>Europe/Warsaw</span>");
        assertThat(html).containsPattern("data-now=\"\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\"");
        assertThat(html).containsPattern("id=\"gapInput\"[^>]*value=\"10\"");
    }

    /** Guard: the shared pinch has to be defined before the page script that calls it, on both pages. */
    @Test
    void theSharedPinchScriptLoadsBeforeThePageScript() throws Exception {
        String chart = mockMvc.perform(get("/chart")).andReturn().getResponse().getContentAsString();
        assertThat(tracksHtml().indexOf("/js/common/stage-pinch.js")).as("/tracks").isPositive()
                .isLessThan(tracksHtml().indexOf("/js/tracks-script.js"));
        assertThat(chart.indexOf("/js/common/stage-pinch.js")).as("/chart").isPositive()
                .isLessThan(chart.indexOf("/js/chart-script.js"));
        assertThat(MarkupSupport.staticSource("js/tracks-script.js")).as("/tracks binds the pinch")
                .containsPattern("bindStagePinch\\(\\s*konvaStage\\s*,");
    }

    /** Guard: the stage follows its box through a ResizeObserver, not the window, or a rotation leaves it stale. */
    @Test
    void theStageFollowsItsBoxNotTheWindow() throws Exception {
        String script = MarkupSupport.staticSource("js/tracks-script.js");
        assertThat(script).doesNotContainPattern("window\\s*\\.addEventListener\\(\\s*'resize'")
                .containsPattern("new\\s+ResizeObserver\\([\\s\\S]*?\\)\\s*\\.observe\\(\\s*container\\s*\\)");
    }

    /** Guard: the map takes the whole width (chart.css) and the settings drawer lies over its right, not beside it. */
    @Test
    void theMapFillsTheWidthAndTheDrawerLiesOverIt() throws Exception {
        String css = MarkupSupport.staticSource("css/tracks.css");
        assertThat(css).doesNotContainPattern("aspect-ratio:\\s*210")
                .containsPattern("\\.tracks-drawer\\s*\\{\\s*position:\\s*absolute")
                .containsPattern("\\.tracks-drawer\\.closed\\s*\\{\\s*transform:\\s*translateX\\(var\\(--drawer-w\\)\\)")
                .containsPattern("--rail-w:\\s*48px").containsPattern("--drawer-w:\\s*400px")
                .doesNotContainPattern("\\.tracks-panel\\s*\\{\\s*flex:\\s*0 0 400px");
        assertThat(MarkupSupport.staticSource("css/chart.css")).containsPattern("\\.map-pane\\s*\\{\\s*flex:\\s*1 1 auto");
        assertThat(tracksHtml()).containsPattern("(?s)class=\"map-pane\">.*<aside class=\"tracks-drawer\"");
    }

    /** Guard: the rail is a nav of four icon buttons holding the page's only Refresh / Print frame / Print; the toggle is a disclosure. */
    @Test
    void theRailHoldsTheActionsAndTheToggleControlsTheDrawerBody() throws Exception {
        String html = tracksHtml();
        Matcher rail = Pattern.compile("(?s)<nav class=\"tracks-rail\" aria-label=\"Track actions\">(.*?)</nav>").matcher(html);
        assertThat(rail.find()).as("rail").isTrue();
        assertThat(rail.group(1)).contains("id=\"drawerToggle\"", "id=\"refreshBtn\"", "id=\"printFrameBtn\"", "id=\"printBtn\"")
                .containsPattern("id=\"drawerToggle\"[^>]*aria-label=\"Settings\"")
                .containsPattern("id=\"drawerToggle\"[^>]*aria-expanded=\"true\"[^>]*aria-controls=\"tracksDrawerBody\"")
                .containsPattern("<div class=\"print-section\"[^>]*>\\s*<div class=\"tracks-rail-group\">")
                .doesNotContain("role=\"toolbar\"");
        assertThat(rail.group(1).split("<button", -1)).as("four icons and the sheet's close button").hasSize(6);
        for (String id : new String[] {"drawerToggle", "refreshBtn", "printFrameBtn", "printBtn", "refreshDrawerBtn", "clearBtn"}) {
            assertThat(html.split("id=\"" + id + "\"", -1)).as(id + " once").hasSize(2);
        }
        assertThat(html).contains("id=\"tracksDrawerBody\"", "Track settings</h2>");
    }

    /** Guard: a closed body is inert, the state is stored, P toggles, the stage is re-fitted by applyInsets, motion can be turned off. */
    @Test
    void theDrawerStateIsInertStoredAndHasAShortcutAndReducedMotion() throws Exception {
        String script = MarkupSupport.staticSource("js/tracks-script.js");
        assertThat(script).containsPattern("drawerBody\\.inert\\s*=")
                .containsPattern("drawerToggle\\.setAttribute\\('aria-expanded'")
                .containsPattern("speed:\\s*Number\\(speedSlider\\.value\\),\\s*drawerOpen")
                .containsPattern("typeof saved\\.drawerOpen === 'boolean'")
                .containsPattern("keys:\\s*\\['p', 'P'\\],\\s*label:\\s*'P'")
                .containsPattern("wideLayout\\.addEventListener\\('change',\\s*syncDrawer\\)")
                .containsPattern("--rail-w")
                .containsPattern("exporting\\s*=\\s*true")
                // D13: only a touch screen below 1200 px starts closed; D12: drawn tracks close the phone sheet
                .containsPattern("!\\(coarsePointer\\.matches && window\\.innerWidth < DRAWER_OPEN_MIN_WIDTH\\)")
                .containsPattern("if \\(sheetOpen && drewNow\\) setSheetOpen\\(false\\)")
                .containsPattern("drewNow = showResult\\(")
                .containsPattern("revealResult\\(false\\)")
                // the page applies its insets: the expanded bar only (D14), the drawer only in the wide layout
                .containsPattern("mapInsets\\s*=\\s*viewInsets\\(\\)")
                .containsPattern("bottom:\\s*replayBarOpen \\? replayBar\\.offsetHeight : 0")
                .containsPattern("wideLayout\\.matches \\? px\\('--rail-w'\\)")
                // the device default is not stored as if the user chose it
                .containsPattern("drawerOpen: drawerChosen \\? drawerOpen : undefined")
                // P opens the sheet where the drawer toggle is hidden; the sheet mirrors the result for a screen reader
                .containsPattern("wideLayout\\.matches \\? press\\(drawerToggle\\) : \\(setSheetOpen\\(true\\), true\\)")
                .containsPattern("sheetStatus\\.textContent = sheetOpen \\? text : ''");
        assertThat(script).as("saved state before initStage").containsPattern("(?m)^syncDrawer\\(\\);\\nsyncReplayBar\\(\\);\\ninitStage\\(\\);$");
        assertThat(MarkupSupport.staticSource("css/tracks.css")).containsPattern(
                "(?s)@media \\(prefers-reduced-motion: reduce\\)\\s*\\{\\s*\\.tracks-drawer[^}]*transition:\\s*none");
    }

    /** Guard: the map reaches the screen bottom (--header-h from JS, observed) and the message is a map notice. */
    @Test
    void theMapReachesTheBottomAndTheMessageIsAMapNotice() throws Exception {
        String css = MarkupSupport.staticSource("css/tracks.css");
        assertThat(css).containsPattern("100svh - var\\(--header-h, 3rem\\)\\);")
                .doesNotContain("--replay-bar-h))")
                .doesNotContain("85svh").doesNotContain("85vh")
                .containsPattern("#tracksMessage:empty\\s*\\{\\s*margin:\\s*0 !important;\\s*padding:\\s*0 !important;\\s*border:\\s*0;\\s*\\}")
                .containsPattern("#tracksMessage\\s*\\{\\s*white-space:\\s*pre-line");
        assertThat(MarkupSupport.staticSource("js/tracks-script.js"))
                .containsPattern("setProperty\\('--header-h',\\s*pageHeader\\.offsetHeight")
                .containsPattern("new ResizeObserver\\(setHeaderHeight\\)\\.observe\\(pageHeader\\)");
        assertThat(tracksHtml()).containsPattern(
                "(?s)class=\"map-notices\">\\s*<!--[^>]*-->\\s*<div id=\"tracksMessage\"[^>]*role=\"status\"");
    }

    /** Guard: insets are one global read by both map functions (the drag bound calls clampToMap too); /chart never sets it. */
    @Test
    void theMapInsetsAreOneGlobalThatChartNeverSets() throws Exception {
        String map = MarkupSupport.staticSource("js/common/map-image.js");
        assertThat(map).containsPattern("let\\s+mapInsets\\s*=\\s*\\{right:\\s*0,\\s*bottom:\\s*0\\}")
                .containsPattern("function wholeMapScale\\([^)]*\\)\\s*\\{[^}]*mapInsets\\.right[^}]*mapInsets\\.bottom")
                .containsPattern("function clampToMap\\([^)]*\\)\\s*\\{[\\s\\S]*?mapInsets\\.right[\\s\\S]*?mapInsets\\.bottom");
        assertThat(MarkupSupport.staticSource("js/chart-script.js")).doesNotContainPattern("mapInsets\\s*(=[^=]|\\.\\w+\\s*=[^=])");
    }

    /** Owner's decision: only a print frame is printed, so Print waits for one and the page says so. */
    @Test
    void printNeedsAPrintFrame() throws Exception {
        assertThat(tracksHtml()).contains("Print needs a drawing and a print frame.")
                .containsPattern("id=\"printFrameBtn\"[^>]*aria-pressed=\"false\"")
                .doesNotContain("the current view is printed", "removeFrameBtn");
        assertThat(MarkupSupport.staticSource("js/tracks-script.js"))
                .containsPattern("printBtn\\.disabled\\s*=\\s*loading\\s*\\|\\|\\s*!drawn\\s*\\|\\|\\s*!printFrame")
                .containsPattern("printFrame \\? removeFrame\\(\\) : placeFrame\\(\\)")
                .containsPattern("setAttribute\\('aria-pressed',\\s*!!printFrame\\)");
    }

    /**
     * Guard: a hidden button (Print frame on touch) must not be pressed by its key; Refresh scrolls its result into
     * view, the replay bar stopping above the bottom nav; a scrub ends only for the finger that started it, a second
     * finger cannot take it over, and a scrub released at the end does not restart the replay.
     */
    @Test
    void aHiddenButtonIsNotPressedAndTheResultIsRevealed() throws Exception {
        String script = MarkupSupport.staticSource("js/tracks-script.js");
        assertThat(script).containsPattern("const\\s+press\\s*=[^\\n]*getClientRects\\(\\)");
        int start = script.indexOf("async function refresh");
        assertThat(start).as("refresh").isNotNegative();
        assertThat(script.substring(start, script.indexOf("\n}", start))).contains("revealResult(drewNow)");
        assertThat(MarkupSupport.staticSource("css/tracks.css")).containsPattern("scroll-margin-bottom:\\s*var\\(--stack-chrome\\)");
        assertThat(script).containsPattern("e\\.pointerId\\s*!==\\s*scrubPointer")
                .containsPattern("if\\s*\\(\\s*scrubPointer\\s*!==\\s*null\\s*\\)\\s*return")
                .containsPattern("wasPlaying\\s*&&\\s*clockT\\s*<\\s*replayEnd");
    }

    /** Guard: the replay bar is a collapsible overlay; the skip buttons are gone (J / L remain), S and Esc act directly. */
    @Test
    void theReplayBarCollapsesAndTheKeysDoNotNeedItsButtons() throws Exception {
        assertThat(tracksHtml()).containsPattern("id=\"replayBarToggle\"[^>]*data-keys=\"B\"[^>]*aria-expanded=\"true\"[^>]*aria-controls=\"replayBarBody\"")
                .contains("id=\"replayBarBody\"")
                .doesNotContain("id=\"backBtn\"").doesNotContain("id=\"forwardBtn\"")
                .containsPattern("id=\"replayClock\"[^>]*aria-live=\"off\"");
        String script = MarkupSupport.staticSource("js/tracks-script.js");
        assertThat(script).containsPattern("keys:\\s*\\['b', 'B'\\],\\s*label:\\s*'B'")
                .containsPattern("speed:\\s*Number\\(speedSlider\\.value\\),\\s*drawerOpen: drawerChosen \\? drawerOpen : undefined,\\s*replayBarOpen")
                .containsPattern("typeof saved\\.replayBarOpen === 'boolean' \\? saved\\.replayBarOpen : !coarsePointer\\.matches")
                .containsPattern("new ResizeObserver\\([^;]*replayBar\\.offsetHeight")
                .containsPattern("run:\\s*stopReplay\\}").containsPattern("run:\\s*resetByKey\\}")
                .doesNotContain("press(stopBtn)").doesNotContain("press(resetBtn)")
                .doesNotContain("backBtn").doesNotContain("forwardBtn");
        assertThat(MarkupSupport.staticSource("css/tracks.css"))
                .containsPattern("(?s)\\.replay-bar\\s*\\{\\s*position:\\s*absolute;\\s*left:\\s*0;\\s*right:\\s*var\\(--inset-right, 0px\\);\\s*bottom:\\s*0;")
                .containsPattern("(?s)@media \\(prefers-reduced-motion: reduce\\)[^@]*\\.replay-bar\\s*\\{\\s*transition:\\s*none")
                .doesNotContain("replay-skip");
    }

    /** Guard: the stacked layout's drawer is a modal bottom sheet opened by a pill; the page behind it is inert. */
    @Test
    void thePhoneSheetIsAModalDialogOpenedByThePill() throws Exception {
        String html = tracksHtml();
        assertThat(html).containsPattern("id=\"settingsPill\"[^>]*aria-controls=\"tracksDrawer\"[^>]*aria-expanded=\"false\"")
                .containsPattern("<aside class=\"tracks-drawer\" id=\"tracksDrawer\"")
                .containsPattern("id=\"sheetCloseBtn\"[^>]*aria-label=\"Close settings\"")
                .contains("id=\"tracksTitle\"", "id=\"tracksBackdrop\"");
        for (String id : new String[] {"settingsPill", "sheetCloseBtn", "tracksBackdrop", "tracksTitle", "tracksDrawer"}) {
            assertThat(html.split("id=\"" + id + "\"", -1)).as(id + " once").hasSize(2);
        }
        String script = MarkupSupport.staticSource("js/tracks-script.js");
        assertThat(script).containsPattern("setAttribute\\('role', 'dialog'\\)")
                .containsPattern("setAttribute\\('aria-modal', 'true'\\)")
                .containsPattern("setAttribute\\('aria-labelledby', 'tracksTitle'\\)")
                .containsPattern("mapBox\\.inert\\s*=\\s*sheetOpen").containsPattern("pageHeader\\.inert\\s*=\\s*sheetOpen")
                .containsPattern("drawer\\.inert\\s*=\\s*!wide && !sheetOpen")
                .containsPattern("if \\(wide\\) sheetOpen = false")
                .containsPattern("addEventListener\\('keydown', onSheetEscape, true\\)")
                .containsPattern("!btn\\.closest\\('\\[inert\\]'\\)")
                .doesNotContainPattern("JSON\\.stringify\\(\\{[^}]*sheetOpen"); // never stored
        String css = MarkupSupport.staticSource("css/tracks.css");
        assertThat(css).containsPattern("\\.tracks-drawer\\.closed\\s*\\{\\s*transform:\\s*translateY\\(100%\\)")
                .containsPattern("max-height:\\s*70vh")
                .containsPattern("(?s)@media \\(prefers-reduced-motion: reduce\\)[^@]*\\.tracks-backdrop,\\s*\\.replay-bar\\s*\\{\\s*transition:\\s*none");
    }

    /** Guard: the script and the stylesheet must agree on when the panel sits beside the map. */
    @Test
    void theSideLayoutMediaQueryIsTheSameInScriptAndStylesheet() throws Exception {
        Matcher js = Pattern.compile("matchMedia\\('([^']+)'\\)")
                .matcher(MarkupSupport.staticSource("js/tracks-script.js"));
        assertThat(js.find()).as("matchMedia literal in tracks-script.js").isTrue();
        Matcher css = Pattern.compile("@media\\s+([^{]+?)\\s*\\{")
                .matcher(MarkupSupport.staticSource("css/tracks.css"));
        assertThat(css.find()).as("first @media in tracks.css").isTrue();
        assertThat(css.group(1)).isEqualTo(js.group(1));
    }

    /** Guard (hull geometry): hulls are sized by hull.scale, never a stage scale; the fixed-size marker is replay-only. */
    @Test
    void hullsUseTheirOwnScaleAndOnlyTheReplayDrawsTheMarker() throws Exception {
        String draw = MarkupSupport.staticSource("js/tracks-draw.js");
        int hulls = draw.indexOf("function hullsSceneFunc");
        int silhouettes = draw.indexOf("function silhouettesSceneFunc");
        assertThat(hulls).isNotNegative();
        assertThat(silhouettes).isNotNegative();
        String hullsBody = draw.substring(hulls, draw.indexOf("\n}", hulls));
        String silhouettesBody = draw.substring(silhouettes, draw.indexOf("\n}", silhouettes));
        assertThat(hullsBody).containsPattern("computeShipVerticesForKonva\\([^)]*\\bhull\\.scale\\b")
                .as("the live zoom (absScale) must not reach the hull geometry")
                .doesNotContainPattern("computeShipVerticesForKonva\\([^;]*absScale")
                .contains("markerRadius");
        assertThat(silhouettesBody).doesNotContain("markerRadius");
    }

    /** Opening /tracks signed out goes to the login form, and signing in comes back to /tracks. */
    @Test
    void aSignedOutVisitorIsSentToLoginAndBroughtBack() throws Exception {
        MockHttpSession session = (MockHttpSession) mockMvc.perform(get("/tracks").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"))
                .andReturn().getRequest().getSession();

        String target = mockMvc.perform(post("/login").session(session).with(csrf())
                        .param("username", "user").param("password", "user"))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        assertThat(target).endsWith("/tracks?continue");
    }

    /** Signing in straight from the login form, with no page to return to, still lands on /name-service. */
    @Test
    void aPlainSignInLandsOnTheNameService() throws Exception {
        mockMvc.perform(post("/login").with(csrf()).param("username", "user").param("password", "user"))
                .andExpect(redirectedUrl("/name-service"));
    }

    /** A thumbnail the browser loaded after the session expired must not become the place the login returns to. */
    @Test
    void anImageLoadIsNotWhereTheLoginReturnsTo() throws Exception {
        MockHttpSession session = (MockHttpSession) mockMvc.perform(get("/custom/image/" + UUID.randomUUID())
                        .param("size", "thumb").header("Accept", "image/avif,image/webp,*/*;q=0.8"))
                .andExpect(status().is3xxRedirection())
                .andReturn().getRequest().getSession();

        mockMvc.perform(post("/login").session(session).with(csrf()).param("username", "user").param("password", "user"))
                .andExpect(redirectedUrl("/name-service"));
    }

    /** Every server call of the page goes through fetchApi, and Print checks the session before it posts. */
    @Test
    void anExpiredSessionIsCaughtBeforeTheRequestIsSent() throws Exception {
        String script = MarkupSupport.staticSource("js/tracks-script.js");
        assertThat(script).doesNotContainPattern("[^.\\w]fetch\\(\\s*['`]/tracks");
        int start = script.indexOf("async function printTracks");
        assertThat(start).as("printTracks").isNotNegative();
        String print = script.substring(start, script.indexOf("\n}", start));
        assertThat(print.indexOf("await fetchApi(")).as("session checked in Print").isNotNegative()
                .isLessThan(print.indexOf("pdfForm.submit()"));
    }

    @Test
    void anAdminOpensTheTracksPage() throws Exception {
        mockMvc.perform(get("/tracks").with(httpBasic("admin", "admin"))).andExpect(status().isOk());
    }

    @Test
    void aSignedOutVisitorSeesNoTracksLink() throws Exception {
        String home = mockMvc.perform(get("/")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(home).doesNotContain("href=\"/tracks\"");
    }

    @Test
    void theHullSizesAreRenderedBeforeTheGeometryScript() throws Exception {
        MarkupSupport.assertHullsDefinedBefore(tracksHtml());
    }
}
