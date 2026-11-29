// Reviewed fixture bytes and ordered Kotlin test roster. Changes require review.
export const fixtureInputs = Object.freeze({
  schema: 'INTEGRATION_TIMER_FIXTURE_INPUTS_V1',
  files: Object.freeze({
    'IntegrationApprovalTimerTest.kt': Object.freeze({
      bytes: 6377,
      sha256: 'ca95ca3e976c82ff8bc6302b495a25beedc0e7108222bfa27c59b40cb6c23efb',
    }),
    'subject-scaffold.kt.txt': Object.freeze({
      bytes: 3282,
      sha256: '440a36a220092009f429a8365a2f801e64c471dfcfa06aa0aa5b0dd2f6f81f67',
    }),
  }),
  test_methods: Object.freeze([
    'completedSuccessFailureAndCancellationReleaseDeadlineCapture',
    'completedOffscreenConsentRetainsDeadlineUntilMatchingResume',
    'unfinishedConsentSurvivesResumeThenCompletesOnce',
    'unfinishedApprovalDeadlineStillReportsOnceAndReleasesHold',
    'expiredSuccessDeliveredBeforeTimerReportsUnavailableOnce',
    'cancellationRemovesOnlyItsOwnTimerToken',
    'completedOffscreenConsentStillExpiresWithoutResume',
    'completionBeforeTimerRegistrationReturnsCannotResurrectCapture',
  ]),
});
