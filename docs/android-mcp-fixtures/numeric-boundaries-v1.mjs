// Native JavaScript fixture data; serialized only at the host-driver boundary.
// Expected values are fixed vectors, never computed by a duplicate validator.
export default {
  fixture_version: 1,
  notice: 'Exact-byte numeric serialization cases. The runner inserts the specified Java Double in the tool schema, pads only the tool description with ASCII x using the actual JVM JSON serialization length, calls the production Android report-budget helper, then feeds that exact JSON to the production native receipt normalizer. Invalid cases deliberately test only the helper size gate before native structural rejection; they are not valid Android workflow outputs.',
  number_as_java_double: '1.2345678901234567E308',
  provider_request: {
    op: 'plugins',
    mode: 'active',
    show_tools: true,
  },
  report_template: {
    op: 'plugins',
    status: 'ok',
    value: {
      mode: 'active',
      providers: [
        {
          id: 'com.example.notebook/com.example.notebook.McpProviderService',
          label: 'Notebook',
          description: 'Read note counts from notebooks you choose to share.',
          route_ref: '0123456789abcdef0123456789abcdef',
          tools: {
            tools: [
              {
                name: 'numeric_boundary',
                description: '',
                inputSchema: {
                  type: 'object',
                  properties: {
                    n: {
                      type: 'number',
                    },
                  },
                },
              },
            ],
          },
        },
      ],
    },
  },
  cases: [
    {
      case: 'native_at_exact_limit',
      java_bytes: 16383,
      native_bytes: 16384,
      android_helper: 'ok',
      native_receipt: 'ok',
    },
    {
      case: 'java_at_limit_native_over',
      java_bytes: 16384,
      native_bytes: 16385,
      android_helper: 'ok',
      native_receipt: 'size_error',
    },
    {
      case: 'java_over_limit',
      java_bytes: 16385,
      native_bytes: 16386,
      android_helper: 'size_error',
      native_receipt: 'size_error',
    },
    {
      case: 'oversized_wrong_mode',
      java_bytes: 16384,
      native_bytes: 16385,
      android_helper: 'ok',
      native_receipt: 'reject',
      request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
    },
    {
      case: 'oversized_forbidden_nested_marker',
      java_bytes: 16384,
      native_bytes: 16385,
      android_helper: 'ok',
      native_receipt: 'reject',
      mutation: {
        path: ['value', 'providers', 0, 'tools', 'resultType'],
        value: 'complete',
      },
    },
    {
      case: 'oversized_invalid_label',
      java_bytes: 16384,
      native_bytes: 16385,
      android_helper: 'ok',
      native_receipt: 'reject',
      mutation: {
        path: ['value', 'providers', 0, 'label'],
        value: 'L'.repeat(257),
      },
    },
  ],
};
