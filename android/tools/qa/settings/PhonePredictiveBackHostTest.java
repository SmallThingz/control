package dev.aicore.app.phone;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;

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

import java.time.Duration;
import smallthingz.ui.components.NativeScreenTransition;
import smallthingz.ui.components.NativePageTransition;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, manifest = Config.NONE, qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PhonePredictiveBackHostTest {
    private ActivityController<Activity> controller;
    private NativePageTransition.InputRoot inputRoot;
    private FrameLayout content;
    private EditText draft;
    private float previousScale;
    private boolean previousPaused;
    private Duration previousFrameDelay;
    private int commits;
    private int renewals;
    private Object route = new Object();
    private boolean canPreview = true;
    private boolean registered = true;
    private Runnable onRelease = () -> {};
    private NativeScreenTransition entry;
    private PhonePredictiveBack owner;
    private OnBackAnimationCallback callback;

    @Before public void attachContent() throws Exception {
        previousScale = ValueAnimator.getDurationScale();
        previousPaused = ShadowChoreographer.isPaused();
        previousFrameDelay = ShadowChoreographer.getFrameDelay();
        controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        content = new FrameLayout(activity);
        draft = new EditText(activity);
        draft.setSingleLine();
        draft.setShowSoftInputOnFocus(false);
        draft.setText("staged edit");
        content.addView(draft);
        inputRoot = new NativePageTransition.InputRoot(activity);
        inputRoot.addView(content);
        activity.setContentView(inputRoot);
        controller.windowFocusChanged(true);
        advance(64);
        assertTrue(content.isLaidOut() && content.hasWindowFocus());
        assertTrue(draft.requestFocusFromTouch());
        draft.setSelection(2, 6);
        assertTrue(content.isAttachedToWindow() && content.isShown() && content.hasWindowFocus());
        assertEquals(View.VISIBLE, content.getWindowVisibility());
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowChoreographer.setPaused(true);
        setScale(1f);
        entry = new NativeScreenTransition(content);
        owner = newOwner();
        callback = owner;
    }

    @After public void destroyContent() throws Exception {
        try {
            if (owner != null) owner.invalidate();
            if (entry != null) entry.close();
            if (controller != null) controller.pause().stop().destroy();
        } finally {
            ShadowChoreographer.setFrameDelay(previousFrameDelay);
            ShadowChoreographer.setPaused(previousPaused);
            setScale(previousScale);
        }
    }

    private PhonePredictiveBack newOwner() {
        return new PhonePredictiveBack(
            () -> new PhoneBackTarget(content, route, canPreview ? content : null),
            view -> { entry.cancel(); return Unit.INSTANCE; },
            view -> {
                assertSame(content, view);
                if (!entry.isRunning()) entry.cancel();
                onRelease.run();
                return Unit.INSTANCE;
            },
            () -> { commits++; return Unit.INSTANCE; },
            () -> { renewals++; return Unit.INSTANCE; },
            candidate -> registered && candidate == owner,
            view -> NativePageTransition.InputRoot.Companion.blockFrom(view));
    }

    private static void setScale(float scale) throws Exception {
        ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class).invoke(null, scale);
        assertEquals(scale != 0, ValueAnimator.areAnimatorsEnabled());
    }

    private static void advance(int millis) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    private static BackEvent event(float progress) {
        return new BackEvent(0, 100, progress, BackEvent.EDGE_LEFT);
    }

    private void assertResting() {
        assertEquals(1f, content.getAlpha(), 0.001f);
        assertEquals(0f, content.getTranslationY(), 0.001f);
    }

    private void assertDraftPreserved() {
        assertTrue(draft.hasFocus());
        assertEquals("staged edit", draft.getText().toString());
        assertEquals(2, draft.getSelectionStart());
        assertEquals(6, draft.getSelectionEnd());
        assertSame(content, draft.getParent());
    }

    private float assertPose(float progress) {
        float alpha = assertSeeking();
        assertEquals("seek the existing decelerated entry backwards", 1f - progress * progress, alpha, 0.001f);
        return alpha;
    }

    private float assertSeeking() {
        float alpha = content.getAlpha();
        float distance = 8f * content.getResources().getDisplayMetrics().density;
        assertTrue("outgoing content should be partially visible, alpha=" + alpha, alpha > 0f && alpha < 1f);
        assertEquals("reverse the entry translation and fade together",
            (1f - alpha) * distance, content.getTranslationY(), 0.05f);
        return alpha;
    }

    @Test public void seekCanReverseAndCancelReturnsSmoothlyToTheSameEditor() {
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.30f));
        float firstAlpha = assertPose(0.30f);
        callback.onBackProgressed(event(0.80f));
        float lowAlpha = assertPose(0.80f);
        assertTrue(lowAlpha < firstAlpha);
        callback.onBackProgressed(event(0.30f));
        assertEquals("progress follows the finger in either direction", firstAlpha, assertSeeking(), 0.001f);
        callback.onBackProgressed(event(0.80f));
        callback.onBackCancelled();
        assertFalse(inputRoot.admitsSurfaceInput(draft));
        assertEquals("cancel starts at the presented pose", lowAlpha, content.getAlpha(), 0.01f);
        advance(32);
        float returningAlpha = assertSeeking();
        assertTrue("cancel has a visible return frame", returningAlpha > lowAlpha);
        advance(250);
        assertResting();
        assertDraftPreserved();
        assertTrue(inputRoot.admitsSurfaceInput(draft));
        assertEquals(0, commits);
    }

    @Test public void aNewSwipeKeepsThePresentedCancelPoseAndInputLease() {
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.8f));
        callback.onBackCancelled();
        advance(32);
        float returningAlpha = assertSeeking();
        callback.onBackStarted(event(0f));
        assertEquals(returningAlpha, assertSeeking(), 0.001f);
        assertFalse(inputRoot.admitsSurfaceInput(draft));
        callback.onBackProgressed(event(0.6f));
        assertTrue(assertSeeking() < returningAlpha);
        callback.onBackProgressed(event(0f));
        assertEquals(returningAlpha, assertSeeking(), 0.001f);
        owner.invalidate();
        assertResting();
        assertTrue(inputRoot.admitsSurfaceInput(draft));
        assertDraftPreserved();
        assertEquals(0, commits);
    }

    @Test public void committedGestureDeliversBackExactlyOnce() {
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.6f));
        assertPose(0.6f);
        assertDraftPreserved();
        assertEquals(0, commits);
        callback.onBackStarted(event(0f));
        assertPose(0.6f);
        callback.onBackInvoked();
        callback.onBackInvoked();
        advance(300);
        assertEquals(1, commits);
    }

    @Test public void staleWindowCallbacksCannotMoveOrCommitTheReplacement() throws Exception {
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.7f));
        assertPose(0.7f);
        callback.onBackCancelled();
        advance(32);
        assertSeeking();
        OnBackAnimationCallback retired = callback;
        controller.windowFocusChanged(false);
        owner.invalidate();
        assertResting();
        controller.windowFocusChanged(true);
        advance(32);
        assertTrue("replacement window acquired focus", content.hasWindowFocus());
        // Robolectric's window session reapplies its default animation scale on focus gain.
        setScale(1f);
        owner = newOwner();
        callback = owner;
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.4f));
        assertPose(0.4f);
        retired.onBackStarted(event(0f));
        retired.onBackProgressed(event(1f));
        retired.onBackCancelled();
        retired.onBackInvoked();
        advance(250);
        assertPose(0.4f);
        assertEquals(0, commits);
        callback.onBackInvoked();
        advance(250);
        assertEquals(1, commits);
    }

    @Test public void buttonBackWithoutPreviewStillDelivers() {
        callback.onBackInvoked();
        advance(250);
        assertEquals(1, commits);
        assertResting();
    }

    @Test public void staleRegistrationCannotDeliverButtonBack() {
        registered = false;
        callback.onBackInvoked();
        assertEquals(0, commits);
    }

    @Test public void commitRechecksOwnershipAfterPresentationRelease() {
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.8f));
        onRelease = () -> route = new Object();
        callback.onBackInvoked();
        assertEquals(0, commits);
        assertEquals(1, renewals);
        assertResting();
        assertTrue(inputRoot.admitsSurfaceInput(draft));
    }

    @Test public void guardedScreenDefersItsBackDecisionUntilInvoke() {
        canPreview = false;
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.85f));
        assertResting();
        callback.onBackCancelled();
        advance(250);
        assertEquals(0, commits);
        assertDraftPreserved();
        owner = newOwner();
        callback = owner;
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.85f));
        callback.onBackInvoked();
        advance(250);
        assertEquals(1, commits);
    }

    @Test public void disabledMotionPreservesCancelAndCommit() throws Exception {
        setScale(0f);
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(1f));
        assertResting();
        callback.onBackCancelled();
        assertEquals(0, commits);
        assertDraftPreserved();
        owner = newOwner();
        callback = owner;
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.5f));
        callback.onBackInvoked();
        assertEquals(1, commits);
        assertResting();
    }

    @Test public void changingDestinationOnTheSameRootRetiresPendingInvoke() {
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.6f));
        assertPose(0.6f);
        route = new Object();
        owner.recheckTarget();
        assertEquals(1, renewals);
        assertResting();
        callback.onBackProgressed(event(1f));
        callback.onBackInvoked();
        assertResting();
        assertEquals(0, commits);
        assertDraftPreserved();
    }

    @Test public void disablingMotionMidSwipeSettlesOnCancelWithoutNavigating() throws Exception {
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.8f));
        assertPose(0.8f);
        setScale(0f);
        callback.onBackCancelled();
        assertResting();
        callback.onBackInvoked();
        advance(250);
        assertEquals(0, commits);
        assertDraftPreserved();
    }

    @Test public void detachedTargetCannotCommitEvenBeforeItsResolverUpdates() {
        callback.onBackStarted(event(0f));
        callback.onBackProgressed(event(0.8f));
        assertPose(0.8f);
        ((ViewGroup) content.getParent()).removeView(content);
        assertFalse(content.isAttachedToWindow());
        callback.onBackInvoked();
        advance(250);
        assertEquals(0, commits);
        assertResting();
    }
}
