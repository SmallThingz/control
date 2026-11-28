// Reviewed fixture bytes and ordered Kotlin test roster. Changes require review.
export const fixtureInputs = Object.freeze({
  schema: 'INTEGRATION_TIMER_FIXTURE_INPUTS_V1',
  files: Object.freeze({
    'IntegrationApprovalTimerTest.kt': Object.freeze({
      bytes: 5692,
      sha256: '9e4fd40fb237b887a008ac3ad6be2c5acef26fbe8182962aea9736e4415a0f06',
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
    'cancellationRemovesOnlyItsOwnTimerToken',
    'completedOffscreenConsentStillExpiresWithoutResume',
    'completionBeforeTimerRegistrationReturnsCannotResurrectCapture',
  ]),
});
