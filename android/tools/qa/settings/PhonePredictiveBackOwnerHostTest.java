package dev.aicore.app.phone;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.UserManager;
import android.view.View;
import android.widget.ScrollView;
import android.window.BackEvent;

import dev.aicore.app.phone.browser.ClosedBrowserTab;
import dev.aicore.app.phone.browser.PhoneBrowserView;
import kotlin.Unit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.reverb.ReverbControlScreenFrame;
import smallthingz.ui.reverb.onboarding.OnboardingFooterPresentation;
import smallthingz.ui.reverb.onboarding.ReverbOnboardingScreenHost;

import java.time.Duration;

import static org.junit.Assert.*;

/** Drive overlapping entries on the same retained surfaces as PhoneActivity. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w380dp-h720dp-port-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PhonePredictiveBackOwnerHostTest {
    private ActivityController<Activity> controller;
    private PhoneStyle style;
    private PhoneBrowserView browser;
    private ControlExports exports;
    private ReverbControlScreenFrame frame;
    private View onboarding;
    private PhonePredictiveBack owner;
    private String route = "original";
    private int commits, renewals;

    private float previousScale;
    private Duration previousFrameDelay;
    private boolean previouslyPaused;

    @Before public void attachFrame() throws Exception {
        previousScale = ValueAnimator.getDurationScale();
        previousFrameDelay = ShadowChoreographer.getFrameDelay();
        previouslyPaused = ShadowChoreographer.isPaused();
        controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        style = new PhoneStyle(activity, NativeThemeMode.LIGHT);
        ScrollView controls = new ScrollView(activity);
        controls.setVisibility(View.GONE);
        onboarding = hiddenSlot(activity);
        frame = new ReverbControlScreenFrame(activity, style.getReverbTheme(), hiddenSlot(activity),
            hiddenSlot(activity), controls, hiddenSlot(activity), onboarding, style.button("Start", true, () -> Unit.INSTANCE));
        frame.showPrimaryAction(false);
        activity.setContentView(frame);
        controller.windowFocusChanged(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowChoreographer.setPaused(true);
        setScale(1f);
        frame.transitionTo(route);
        finishFrames();
        assertTrue(frame.getContent().isShown() && frame.getContent().hasWindowFocus());
    }

    @After public void releaseFrame() throws Exception {
        try {
            if (owner != null) owner.invalidate();
            if (browser != null) browser.dispose();
            if (exports != null) exports.close();
            if (frame != null) frame.closeOnboardingFooter();
            if (controller != null) controller.pause().stop().destroy();
        } finally {
            setScale(previousScale);
            ShadowChoreographer.setFrameDelay(previousFrameDelay);
            ShadowChoreographer.setPaused(previouslyPaused);
        }
    }

    private void beginSwipe() {
        owner = new PhonePredictiveBack(
            () -> browser == null ? new PhoneBackTarget(frame.getContent(), route, frame.getContent())
                : browser.predictiveBackTarget(frame.getContent()),
            target -> {
                frame.cancelTransition();
                if (target == browser) browser.cancelBackEntryTransition();
                return Unit.INSTANCE;
            },
            target -> { PhonePredictiveBackKt.releaseBackPreview(target, frame, browser); return Unit.INSTANCE; },
            () -> { commits++; return Unit.INSTANCE; }, () -> { renewals++; return Unit.INSTANCE; });
        owner.onBackStarted(new BackEvent(0f, 50f, 0f, BackEvent.EDGE_LEFT));
        owner.onBackProgressed(new BackEvent(0f, 50f, .8f, BackEvent.EDGE_LEFT));
    }

    @Test public void staleReleasePreservesExactPlayingFramePoseAndItsNextFrame() {
        beginSwipe();
        awaitInteriorFrame(frame.getContent());
        frame.transitionTo(route = "new frame");
        awaitInteriorFrame(frame.getContent());
        assertTrue(frame.isTransitionRunning());
        assertReleasePreservesPoses(frame.getContent());
        assertTrue(frame.isTransitionRunning());
        assertEntryContinues(frame.getContent());
    }

    @Test public void pendingFrameEntrySurvivesReleaseBeforeItsFirstFrame() {
        beginSwipe();
        frame.transitionTo(route = "new frame");
        assertResting(frame.getContent());
        assertReleasePreservesPoses(frame.getContent());
        assertTrue(frame.isTransitionRunning());
        awaitInteriorFrame(frame.getContent());
        assertEntryContinues(frame.getContent());
    }

    private void openBrowserOverview() {
        Activity activity = controller.get();
        Shadows.shadowOf(activity.getSystemService(UserManager.class)).setUserUnlocked(true);
        exports = new ControlExports(activity, null, () -> Unit.INSTANCE, () -> null, () -> Unit.INSTANCE,
            (message, tone) -> Unit.INSTANCE, message -> Unit.INSTANCE);
        assertFalse(ControlExports.Companion.getBrowserBusy());
        browser = new PhoneBrowserView(activity, style, new ClosedBrowserTab<Bundle>(), () -> Unit.INSTANCE,
            () -> Unit.INSTANCE, () -> Unit.INSTANCE, () -> Unit.INSTANCE, () -> Unit.INSTANCE);
        frame.getBrowserHost().addView(browser);
        browser.setBrowserForeground(true);
        finishFrames();
        browser.getOnChromeAction().invoke("tabs");
        assertSame(browser, browser.predictiveBackTarget(frame.getContent()).getPreview());
    }

    @Test public void overviewReturnPreservesBothPlayingBrowserAndOuterFrameEntries() {
        openBrowserOverview();
        awaitInteriorFrame(browser);
        beginSwipe();
        assertTrue(browser.goBack()); // showTab() starts the page entry on this same PhoneBrowserView.
        assertSame(frame.getContent(), browser.predictiveBackTarget(frame.getContent()).getPreview());
        frame.transitionTo("new outer frame");
        awaitInteriorFrame(browser);
        awaitInteriorFrame(frame.getContent());
        assertReleasePreservesPoses(browser, frame.getContent());
        assertEntryContinues(browser, frame.getContent());
    }

    @Test public void idleOwnersSettleTheirOwnViewWhileAnOuterEntryKeepsPlaying() {
        beginSwipe();
        awaitInteriorFrame(frame.getContent());
        owner.invalidate();
        assertResting(frame.getContent());

        openBrowserOverview();
        finishFrames();
        beginSwipe();
        awaitInteriorFrame(browser);
        frame.transitionTo("independent frame entry");
        awaitInteriorFrame(frame.getContent());
        Pose outer = Pose.of(frame.getContent());
        owner.invalidate();
        assertResting(browser);
        assertEquals(outer, Pose.of(frame.getContent()));
        assertEntryContinues(frame.getContent());
    }

    @Test public void releasingTheOldFrameLeavesAnIndependentOnboardingEntryAlone() {
        beginSwipe();
        frame.configureOnboardingFooter(style.getReverbTheme(), () -> Unit.INSTANCE, () -> Unit.INSTANCE);
        frame.bindOnboardingFooter(new OnboardingFooterPresentation(0, "Back", "Next", false, true, true));
        frame.transitionTo(route = "onboarding");
        finishFrames();
        frame.bindOnboardingFooter(new OnboardingFooterPresentation(1, "Back", "Done", true, true, true));
        View page = (View) onboarding.getParent();
        ReverbOnboardingScreenHost footer = (ReverbOnboardingScreenHost) page.getParent();
        awaitInteriorFrame(page);
        assertTrue(footer.isTransitionRunning());
        assertResting(frame.getContent());
        assertReleasePreservesPoses(page, frame.getContent());
        assertTrue(footer.isTransitionRunning());
        assertEntryContinues(page);
    }

    private record Pose(float alpha, float offset) {
        static Pose of(View view) { return new Pose(view.getAlpha(), view.getTranslationY()); }
    }

    private void assertReleasePreservesPoses(View... views) {
        Pose[] before = new Pose[views.length];
        for (int i = 0; i < views.length; i++) before[i] = Pose.of(views[i]);
        owner.recheckTarget();
        for (int i = 0; i < views.length; i++) {
            assertEquals("stale release moved the successor", before[i], Pose.of(views[i]));
        }
        owner.onBackInvoked();
        assertEquals(1, renewals);
        assertEquals(0, commits);
    }

    private static void assertEntryContinues(View... views) {
        float[] previous = new float[views.length];
        for (int i = 0; i < views.length; i++) previous[i] = views[i].getAlpha();
        advanceFrame();
        for (int i = 0; i < views.length; i++) assertTrue("entry must advance", views[i].getAlpha() > previous[i]);
        finishFrames();
        for (View view : views) assertResting(view);
    }

    private static void awaitInteriorFrame(View view) {
        for (int n = 0; n < 15 && (view.getAlpha() == 1f || view.getAlpha() == 0f); n++) advanceFrame();
        assertTrue("expected a playing entry", view.getAlpha() > 0f && view.getAlpha() < 1f);
        assertEquals((1f - view.getAlpha()) * 8f * view.getResources().getDisplayMetrics().density,
            view.getTranslationY(), .05f);
    }

    private static void assertResting(View view) {
        assertEquals(1f, view.getAlpha(), 0f);
        assertEquals(0f, view.getTranslationY(), 0f);
    }

    private static View hiddenSlot(Activity activity) {
        View view = new View(activity);
        view.setVisibility(View.GONE);
        return view;
    }

    private static void setScale(float scale) throws Exception {
        ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class).invoke(null, scale);
    }

    private static void advanceFrame() { ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(16)); }
    private static void finishFrames() { for (int n = 0; n < 22; n++) advanceFrame(); }
}
