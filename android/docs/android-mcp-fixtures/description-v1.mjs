// Native JavaScript fixture data; serialized only at the host-driver boundary.
// Expected values are fixed vectors, never computed by a duplicate validator.
export default {
  fixture_version: 1,
  notice: 'Literal normalizer test vectors, not results from an Android run. null input models an absent service.descriptionRes resource or null PackageManager.getText result and is converted to an empty string before calling normalizeAndroidMcpDescription. Byte counts apply to decoded UTF-8 text, not escaped JSON.',
  max_utf8_bytes: 512,
  cases: [
    {
      case: 'missing',
      input: null,
      expected: '',
      expected_utf8_bytes: 0,
    },
    {
      case: 'empty',
      input: '',
      expected: '',
      expected_utf8_bytes: 0,
    },
    {
      case: 'plain',
      input: 'Read note counts from notebooks you choose to share.',
      expected: 'Read note counts from notebooks you choose to share.',
      expected_utf8_bytes: 52,
    },
    {
      case: 'unicode-whitespace',
      input: ' \tRead\n\rnote\u00a0\u2007\u202fcounts\u2028\u2029now\u3000 ',
      expected: 'Read note counts now',
      expected_utf8_bytes: 20,
    },
    {
      case: 'only-whitespace',
      input: '\t \n\u00a0\u2003\u3000',
      expected: '',
      expected_utf8_bytes: 0,
    },
    {
      case: 'iso-controls',
      input: 'A\x00\x01B\x7F\x80C\x9F',
      expected: 'ABC',
      expected_utf8_bytes: 3,
    },
    {
      case: 'bidi-formatting',
      input: 'a\u202ab\u202bc\u202cd\u202de\u202ef\u2066g\u2067h\u2068i\u2069j',
      expected: 'abcdefghij',
      expected_utf8_bytes: 10,
    },
    {
      case: 'only-removed-characters',
      input: '\x00\x7F\u202e\u2066\u2069',
      expected: '',
      expected_utf8_bytes: 0,
    },
    {
      case: 'ascii-exact-boundary',
      input: 'a'.repeat(512),
      expected: 'a'.repeat(512),
      expected_utf8_bytes: 512,
    },
    {
      case: 'ascii-over-boundary',
      input: 'a'.repeat(513),
      expected: 'a'.repeat(512),
      expected_utf8_bytes: 512,
    },
    {
      case: 'two-byte-boundary',
      input: 'é'.repeat(257),
      expected: 'é'.repeat(256),
      expected_utf8_bytes: 512,
    },
    {
      case: 'three-byte-boundary',
      input: '界'.repeat(171),
      expected: '界'.repeat(170),
      expected_utf8_bytes: 510,
    },
    {
      case: 'four-byte-boundary',
      input: '😀'.repeat(129),
      expected: '😀'.repeat(128),
      expected_utf8_bytes: 512,
    },
    {
      case: 'mixed-full-codepoint-fits',
      input: 'a'.repeat(508) + '😀z',
      expected: 'a'.repeat(508) + '😀',
      expected_utf8_bytes: 512,
    },
    {
      case: 'mixed-full-codepoint-does-not-fit',
      input: 'a'.repeat(509) + '😀z',
      expected: 'a'.repeat(509),
      expected_utf8_bytes: 509,
    },
    {
      case: 'untrusted-command-text-remains-data',
      input: 'Open https://example.invalid/ and run a command.',
      expected: 'Open https://example.invalid/ and run a command.',
      expected_utf8_bytes: 48,
    },
  ],
};
