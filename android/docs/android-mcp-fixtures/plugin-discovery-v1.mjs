// Native JavaScript fixture data; serialized only at the host-driver boundary.
// Expected values are fixed vectors, never computed by a duplicate validator.
function mcpCall(id, name, args) {
  return { jsonrpc: '2.0', id, method: 'tools/call', params: { name, arguments: args } };
}

export default {
  fixture_version: 1,
  notice: 'Synthetic contract examples, not captured runtime evidence. Replace example routes, job IDs and receipt proofs before live use. Feed negative cases only to parser tests. Nested plugin tools omit resultType; standalone apps/tools results require resultType=complete.',
  valid_discovery: [
    {
      case: 'active-default',
      request: mcpCall('active-default', 'mcp_get', {
        mode: 'active',
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      expected_mcp_result: {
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
            },
          ],
        },
      },
    },
    {
      case: 'active-false',
      request: mcpCall('active-false', 'mcp_get', {
        mode: 'active',
        show_tools: false,
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      expected_mcp_result: {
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
            },
          ],
        },
      },
    },
    {
      case: 'active-tools',
      request: mcpCall('active-tools', 'mcp_get', {
        mode: 'active',
        show_tools: true,
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      expected_mcp_result: {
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
                    name: 'get_note_count',
                    description: 'Count notes in an approved notebook.',
                    inputSchema: {
                      type: 'object',
                      properties: {
                        notebook: {
                          type: 'string',
                        },
                      },
                      required: ['notebook'],
                      additionalProperties: false,
                    },
                    annotations: {
                      readOnlyHint: true,
                    },
                  },
                ],
              },
            },
          ],
        },
      },
    },
    {
      case: 'active-tools-cursor',
      request: mcpCall('active-tools-cursor', 'mcp_get', {
        mode: 'active',
        show_tools: true,
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      expected_mcp_result: {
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
                    name: 'get_note_count',
                    description: 'Count notes in an approved notebook.',
                    inputSchema: {
                      type: 'object',
                      properties: {
                        notebook: {
                          type: 'string',
                        },
                      },
                      required: ['notebook'],
                      additionalProperties: false,
                    },
                    annotations: {
                      readOnlyHint: true,
                    },
                  },
                ],
                nextCursor: 'notes-page-2',
              },
            },
          ],
        },
      },
    },
    {
      case: 'active-empty-tools',
      request: mcpCall('active-empty-tools', 'mcp_get', {
        mode: 'active',
        show_tools: true,
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      expected_mcp_result: {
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
                tools: [],
              },
            },
          ],
        },
      },
    },
    {
      case: 'inactive-default',
      request: mcpCall('inactive-default', 'mcp_get', {
        mode: 'inactive',
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      expected_mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'Read note counts from notebooks you choose to share.',
            },
          ],
        },
      },
    },
    {
      case: 'inactive-false',
      request: mcpCall('inactive-false', 'mcp_get', {
        mode: 'inactive',
        show_tools: false,
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      expected_mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'Read note counts from notebooks you choose to share.',
            },
          ],
        },
      },
    },
    {
      case: 'active-empty',
      request: mcpCall('active-empty', 'mcp_get', {
        mode: 'active',
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      expected_mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'active',
          providers: [],
        },
      },
    },
    {
      case: 'inactive-empty',
      request: mcpCall('inactive-empty', 'mcp_get', {
        mode: 'inactive',
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      expected_mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [],
        },
      },
    },
    {
      case: 'active-missing-manifest-description',
      request: mcpCall('active-missing-manifest-description', 'mcp_get', {
        mode: 'active',
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      expected_mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'active',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: '',
              route_ref: '0123456789abcdef0123456789abcdef',
            },
          ],
        },
      },
    },
    {
      case: 'inactive-missing-manifest-description',
      request: mcpCall('inactive-missing-manifest-description', 'mcp_get', {
        mode: 'inactive',
      }),
      expected_provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      expected_mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: '',
            },
          ],
        },
      },
    },
  ],
  legacy_static_requests: [
    mcpCall('legacy-0', 'mcp_get', {}),
    mcpCall('legacy-1', 'mcp_get', {
      show_tools: true,
    }),
    mcpCall('legacy-2', 'mcp_get', {
      name: 'apps',
    }),
    mcpCall('legacy-3', 'mcp_get', {
      name: 'apps',
      show_tools: true,
    }),
    mcpCall('legacy-4', 'mcp_get', {
      name: 'apps/call',
    }),
  ],
  invalid_mcp_get: [
    {
      case: 'unknown-mode',
      request: mcpCall('unknown-mode', 'mcp_get', {
        mode: 'all',
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'case-sensitive-mode',
      request: mcpCall('case-sensitive-mode', 'mcp_get', {
        mode: 'Active',
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'empty-mode',
      request: mcpCall('empty-mode', 'mcp_get', {
        mode: '',
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'null-mode',
      request: mcpCall('null-mode', 'mcp_get', {
        mode: null,
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'boolean-mode',
      request: mcpCall('boolean-mode', 'mcp_get', {
        mode: true,
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'array-mode',
      request: mcpCall('array-mode', 'mcp_get', {
        mode: ['active'],
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'name-and-mode',
      request: mcpCall('name-and-mode', 'mcp_get', {
        name: 'apps',
        mode: 'active',
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'named-tool-and-mode',
      request: mcpCall('named-tool-and-mode', 'mcp_get', {
        name: 'apps/call',
        mode: 'inactive',
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'inactive-tools',
      request: mcpCall('inactive-tools', 'mcp_get', {
        mode: 'inactive',
        show_tools: true,
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'string-show-tools',
      request: mcpCall('string-show-tools', 'mcp_get', {
        mode: 'active',
        show_tools: 'true',
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'number-show-tools',
      request: mcpCall('number-show-tools', 'mcp_get', {
        mode: 'active',
        show_tools: 1,
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'null-show-tools',
      request: mcpCall('null-show-tools', 'mcp_get', {
        mode: 'active',
        show_tools: null,
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'unknown-option',
      request: mcpCall('unknown-option', 'mcp_get', {
        mode: 'active',
        cursor: 'page-2',
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'legacy-invalid-show-tools',
      request: mcpCall('legacy-invalid-show-tools', 'mcp_get', {
        name: 'apps',
        show_tools: 'true',
      }),
      expected: 'reject-before-queue',
    },
    {
      case: 'legacy-unknown-option',
      request: mcpCall('legacy-unknown-option', 'mcp_get', {
        name: 'apps',
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
      }),
      expected: 'reject-before-queue',
    },
  ],
  invalid_provider_requests: [
    {
      case: 'missing-mode',
      provider_request: {
        op: 'plugins',
      },
      expected: 'reject',
    },
    {
      case: 'unknown-mode',
      provider_request: {
        op: 'plugins',
        mode: 'all',
      },
      expected: 'reject',
    },
    {
      case: 'null-mode',
      provider_request: {
        op: 'plugins',
        mode: null,
      },
      expected: 'reject',
    },
    {
      case: 'inactive-tools',
      provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: true,
      },
      expected: 'reject',
    },
    {
      case: 'invalid-boolean',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: 'false',
      },
      expected: 'reject',
    },
    {
      case: 'extraneous-provider',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
      },
      expected: 'reject',
    },
    {
      case: 'extraneous-route',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        route_ref: '0123456789abcdef0123456789abcdef',
      },
      expected: 'reject',
    },
  ],
  invalid_results: [
    {
      case: 'wrong-mode',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'Read note counts from notebooks you choose to share.',
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'missing-description',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'active',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              route_ref: '0123456789abcdef0123456789abcdef',
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'non-string-description',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'active',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: false,
              route_ref: '0123456789abcdef0123456789abcdef',
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'inactive-route',
      provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'Read note counts from notebooks you choose to share.',
              route_ref: '0123456789abcdef0123456789abcdef',
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'inactive-tools',
      provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'Read note counts from notebooks you choose to share.',
              tools: {
                tools: [
                  {
                    name: 'get_note_count',
                    description: 'Count notes in an approved notebook.',
                    inputSchema: {
                      type: 'object',
                      properties: {
                        notebook: {
                          type: 'string',
                        },
                      },
                      required: ['notebook'],
                      additionalProperties: false,
                    },
                    annotations: {
                      readOnlyHint: true,
                    },
                  },
                ],
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'inactive-enabled-field',
      provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'Read note counts from notebooks you choose to share.',
              enabled: false,
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'unrequested-tools',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      mcp_result: {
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
                    name: 'get_note_count',
                    description: 'Count notes in an approved notebook.',
                    inputSchema: {
                      type: 'object',
                      properties: {
                        notebook: {
                          type: 'string',
                        },
                      },
                      required: ['notebook'],
                      additionalProperties: false,
                    },
                    annotations: {
                      readOnlyHint: true,
                    },
                  },
                ],
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'bare-tools-array',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      mcp_result: {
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
              tools: [
                {
                  name: 'get_note_count',
                  description: 'Count notes in an approved notebook.',
                  inputSchema: {
                    type: 'object',
                    properties: {
                      notebook: {
                        type: 'string',
                      },
                    },
                    required: ['notebook'],
                    additionalProperties: false,
                  },
                  annotations: {
                    readOnlyHint: true,
                  },
                },
              ],
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'forbidden-nested-result-marker',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      mcp_result: {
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
                    name: 'get_note_count',
                    description: 'Count notes in an approved notebook.',
                    inputSchema: {
                      type: 'object',
                      properties: {
                        notebook: {
                          type: 'string',
                        },
                      },
                      required: ['notebook'],
                      additionalProperties: false,
                    },
                    annotations: {
                      readOnlyHint: true,
                    },
                  },
                ],
                resultType: 'complete',
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'forbidden-nested-partial-marker',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      mcp_result: {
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
                    name: 'get_note_count',
                    description: 'Count notes in an approved notebook.',
                    inputSchema: {
                      type: 'object',
                      properties: {
                        notebook: {
                          type: 'string',
                        },
                      },
                      required: ['notebook'],
                      additionalProperties: false,
                    },
                    annotations: {
                      readOnlyHint: true,
                    },
                  },
                ],
                resultType: 'partial',
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'invalid-tool-name',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      mcp_result: {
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
                    name: 'not a tool name',
                    inputSchema: {},
                  },
                ],
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'invalid-input-schema',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      mcp_result: {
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
                    name: 'get_note_count',
                    inputSchema: [],
                  },
                ],
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'empty-cursor',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: true,
      },
      mcp_result: {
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
                    name: 'get_note_count',
                    description: 'Count notes in an approved notebook.',
                    inputSchema: {
                      type: 'object',
                      properties: {
                        notebook: {
                          type: 'string',
                        },
                      },
                      required: ['notebook'],
                      additionalProperties: false,
                    },
                    annotations: {
                      readOnlyHint: true,
                    },
                  },
                ],
                nextCursor: '',
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'description-byte-overflow',
      provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'é'.repeat(257),
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'label-byte-overflow',
      provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: '界'.repeat(86),
              description: 'Read note counts from notebooks you choose to share.',
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'too-many-providers',
      provider_request: {
        op: 'plugins',
        mode: 'inactive',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'inactive',
          providers: [
            {
              id: 'com.example.p0/com.example.p0.Service',
              label: 'P0',
              description: '',
            },
            {
              id: 'com.example.p1/com.example.p1.Service',
              label: 'P1',
              description: '',
            },
            {
              id: 'com.example.p2/com.example.p2.Service',
              label: 'P2',
              description: '',
            },
            {
              id: 'com.example.p3/com.example.p3.Service',
              label: 'P3',
              description: '',
            },
            {
              id: 'com.example.p4/com.example.p4.Service',
              label: 'P4',
              description: '',
            },
            {
              id: 'com.example.p5/com.example.p5.Service',
              label: 'P5',
              description: '',
            },
            {
              id: 'com.example.p6/com.example.p6.Service',
              label: 'P6',
              description: '',
            },
            {
              id: 'com.example.p7/com.example.p7.Service',
              label: 'P7',
              description: '',
            },
            {
              id: 'com.example.p8/com.example.p8.Service',
              label: 'P8',
              description: '',
            },
            {
              id: 'com.example.p9/com.example.p9.Service',
              label: 'P9',
              description: '',
            },
            {
              id: 'com.example.p10/com.example.p10.Service',
              label: 'P10',
              description: '',
            },
            {
              id: 'com.example.p11/com.example.p11.Service',
              label: 'P11',
              description: '',
            },
            {
              id: 'com.example.p12/com.example.p12.Service',
              label: 'P12',
              description: '',
            },
            {
              id: 'com.example.p13/com.example.p13.Service',
              label: 'P13',
              description: '',
            },
            {
              id: 'com.example.p14/com.example.p14.Service',
              label: 'P14',
              description: '',
            },
            {
              id: 'com.example.p15/com.example.p15.Service',
              label: 'P15',
              description: '',
            },
            {
              id: 'com.example.p16/com.example.p16.Service',
              label: 'P16',
              description: '',
            },
            {
              id: 'com.example.p17/com.example.p17.Service',
              label: 'P17',
              description: '',
            },
            {
              id: 'com.example.p18/com.example.p18.Service',
              label: 'P18',
              description: '',
            },
            {
              id: 'com.example.p19/com.example.p19.Service',
              label: 'P19',
              description: '',
            },
            {
              id: 'com.example.p20/com.example.p20.Service',
              label: 'P20',
              description: '',
            },
            {
              id: 'com.example.p21/com.example.p21.Service',
              label: 'P21',
              description: '',
            },
            {
              id: 'com.example.p22/com.example.p22.Service',
              label: 'P22',
              description: '',
            },
            {
              id: 'com.example.p23/com.example.p23.Service',
              label: 'P23',
              description: '',
            },
            {
              id: 'com.example.p24/com.example.p24.Service',
              label: 'P24',
              description: '',
            },
            {
              id: 'com.example.p25/com.example.p25.Service',
              label: 'P25',
              description: '',
            },
            {
              id: 'com.example.p26/com.example.p26.Service',
              label: 'P26',
              description: '',
            },
            {
              id: 'com.example.p27/com.example.p27.Service',
              label: 'P27',
              description: '',
            },
            {
              id: 'com.example.p28/com.example.p28.Service',
              label: 'P28',
              description: '',
            },
            {
              id: 'com.example.p29/com.example.p29.Service',
              label: 'P29',
              description: '',
            },
            {
              id: 'com.example.p30/com.example.p30.Service',
              label: 'P30',
              description: '',
            },
            {
              id: 'com.example.p31/com.example.p31.Service',
              label: 'P31',
              description: '',
            },
            {
              id: 'com.example.p32/com.example.p32.Service',
              label: 'P32',
              description: '',
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'aggregate-result-overflow',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      mcp_result: {
        op: 'plugins',
        status: 'ok',
        value: {
          mode: 'active',
          providers: [
            {
              id: 'com.example.p0/com.example.p0.Service',
              label: 'P0',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p1/com.example.p1.Service',
              label: 'P1',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p2/com.example.p2.Service',
              label: 'P2',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p3/com.example.p3.Service',
              label: 'P3',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p4/com.example.p4.Service',
              label: 'P4',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p5/com.example.p5.Service',
              label: 'P5',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p6/com.example.p6.Service',
              label: 'P6',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p7/com.example.p7.Service',
              label: 'P7',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p8/com.example.p8.Service',
              label: 'P8',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p9/com.example.p9.Service',
              label: 'P9',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p10/com.example.p10.Service',
              label: 'P10',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p11/com.example.p11.Service',
              label: 'P11',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p12/com.example.p12.Service',
              label: 'P12',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p13/com.example.p13.Service',
              label: 'P13',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p14/com.example.p14.Service',
              label: 'P14',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p15/com.example.p15.Service',
              label: 'P15',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p16/com.example.p16.Service',
              label: 'P16',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p17/com.example.p17.Service',
              label: 'P17',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p18/com.example.p18.Service',
              label: 'P18',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p19/com.example.p19.Service',
              label: 'P19',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p20/com.example.p20.Service',
              label: 'P20',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p21/com.example.p21.Service',
              label: 'P21',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p22/com.example.p22.Service',
              label: 'P22',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p23/com.example.p23.Service',
              label: 'P23',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p24/com.example.p24.Service',
              label: 'P24',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p25/com.example.p25.Service',
              label: 'P25',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p26/com.example.p26.Service',
              label: 'P26',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p27/com.example.p27.Service',
              label: 'P27',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p28/com.example.p28.Service',
              label: 'P28',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p29/com.example.p29.Service',
              label: 'P29',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p30/com.example.p30.Service',
              label: 'P30',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
            {
              id: 'com.example.p31/com.example.p31.Service',
              label: 'P31',
              description: 'a'.repeat(512),
              route_ref: '0123456789abcdef0123456789abcdef',
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'extra-value-key',
      provider_request: {
        op: 'plugins',
        mode: 'active',
        show_tools: false,
      },
      mcp_result: {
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
            },
          ],
          nextCursor: 'not-a-plugin-cursor',
        },
      },
      expected: 'reject',
    },
  ],
  legacy_description_compatibility: [
    {
      case: 'providers-old-no-description',
      provider_request: {
        op: 'providers',
      },
      mcp_result: {
        op: 'providers',
        status: 'ok',
        value: {
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              route_ref: '0123456789abcdef0123456789abcdef',
            },
          ],
        },
      },
      expected: 'accept-by-updated-bridge',
    },
    {
      case: 'providers-new-description',
      provider_request: {
        op: 'providers',
      },
      mcp_result: {
        op: 'providers',
        status: 'ok',
        value: {
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'Read note counts from notebooks you choose to share.',
              route_ref: '0123456789abcdef0123456789abcdef',
            },
          ],
        },
      },
      expected: 'accept-by-updated-bridge',
    },
    {
      case: 'discover-old-no-description',
      provider_request: {
        op: 'discover',
      },
      mcp_result: {
        op: 'discover',
        status: 'ok',
        value: {
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              enabled: true,
            },
          ],
        },
      },
      expected: 'accept-by-updated-bridge',
    },
    {
      case: 'discover-new-description',
      provider_request: {
        op: 'discover',
      },
      mcp_result: {
        op: 'discover',
        status: 'ok',
        value: {
          providers: [
            {
              id: 'com.example.notebook/com.example.notebook.McpProviderService',
              label: 'Notebook',
              description: 'Read note counts from notebooks you choose to share.',
              enabled: true,
            },
          ],
        },
      },
      expected: 'accept-by-updated-bridge',
    },
  ],
  receipt_examples: {
    submission_body: {
      id: '1'.repeat(32),
      outcome: 'queued',
      receipt_proof: '2'.repeat(64),
    },
    read_request: mcpCall('read-discovery', 'job', {
      op: 'get',
      id: '1'.repeat(32),
      receipt_proof: '2'.repeat(64),
    }),
    completed_body: {
      id: '1'.repeat(32),
      outcome: 'completed',
      mcp_result: {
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
            },
          ],
        },
      },
    },
    completed_error_body: {
      id: '1'.repeat(32),
      outcome: 'completed',
      mcp_result: {
        op: 'plugins',
        status: 'error',
        error: 'provider_result_too_large',
      },
    },
    denied_approval_body: {
      id: '1'.repeat(32),
      outcome: 'denied',
    },
  },
  workflow_requests: {
    request_connection: mcpCall('connect-notebook', 'mcp', {
      source: 'apps',
      tool: 'request_enable',
      arguments: {
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
      },
    }),
    refresh_active: mcpCall('refresh-active', 'mcp_get', {
      mode: 'active',
      show_tools: true,
    }),
    list_tools: mcpCall('list-notebook-tools', 'mcp', {
      source: 'apps',
      tool: 'tools',
      arguments: {
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
        route_ref: '0123456789abcdef0123456789abcdef',
      },
    }),
    next_tools_page: mcpCall('next-notebook-tools', 'mcp', {
      source: 'apps',
      tool: 'tools',
      arguments: {
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
        route_ref: '0123456789abcdef0123456789abcdef',
        cursor: 'notes-page-2',
      },
    }),
    call_tool: mcpCall('count-notes', 'mcp', {
      source: 'apps',
      tool: 'call',
      arguments: {
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
        route_ref: '0123456789abcdef0123456789abcdef',
        tool: 'get_note_count',
        arguments: {
          notebook: 'Work',
        },
      },
    }),
  },
  stable_partition_cases: [
    {
      case: 'enabled-granted',
      installed_eligible: true,
      local_opt_in: true,
      provider_access: 'granted',
      current_route: true,
      expected_mode: 'active',
    },
    {
      case: 'disabled-with-provider-grant',
      installed_eligible: true,
      local_opt_in: false,
      provider_access: 'granted',
      current_route: false,
      expected_mode: 'inactive',
    },
    {
      case: 'disabled-without-provider-grant',
      installed_eligible: true,
      local_opt_in: false,
      provider_access: 'denied',
      current_route: false,
      expected_mode: 'inactive',
    },
    {
      case: 'enabled-denied',
      installed_eligible: true,
      local_opt_in: true,
      provider_access: 'denied',
      current_route: true,
      expected_mode: 'inactive',
    },
    {
      case: 'enabled-unavailable',
      installed_eligible: true,
      local_opt_in: true,
      provider_access: 'unavailable',
      current_route: true,
      expected_mode: 'inactive',
    },
    {
      case: 'ineligible-service',
      installed_eligible: false,
      local_opt_in: false,
      provider_access: 'unavailable',
      current_route: false,
      expected_mode: null,
    },
    {
      case: 'uninstalled-service',
      installed_eligible: false,
      local_opt_in: true,
      provider_access: 'unavailable',
      current_route: false,
      expected_mode: null,
    },
  ],
  stateful_implementation_scenarios: [
    {
      case: 'route-revoked-during-tools-list',
      event: 'Disable the provider after route capture and before publication.',
      required_behavior: 'Do not publish the captured route or tools as usable; old routed calls stay rejected.',
    },
    {
      case: 'route-generation-replaced',
      event: 'Disable and re-enable the same installed provider.',
      required_behavior: 'The old route stays rejected; active discovery supplies a new route only after authorization.',
    },
    {
      case: 'installation-replaced',
      event: 'Change installed identity between enumeration and dispatch.',
      required_behavior: 'Reject the old installation route; do not publish its capabilities.',
    },
    {
      case: 'approval-denied',
      event: 'Reject the matching visible Control connection prompt.',
      required_behavior: 'The approval job is denied; no new local opt-in or route is created.',
    },
    {
      case: 'provider-consent-denied',
      event: 'Accept Control approval but deny the provider consent.',
      required_behavior: 'Do not report enabled=true or create a usable route.',
    },
    {
      case: 'disabled-description-read',
      event: 'Discover a disabled installed provider with a manifest description.',
      required_behavior: 'Return normalized metadata without binding that provider.',
    },
    {
      case: 'admission-withdrawn',
      event: 'Revoke admission or change the protected UI generation before dispatch/publication.',
      required_behavior: 'Do not execute or publish under the withdrawn authorization.',
    },
    {
      case: 'receipt-proof-expired',
      event: 'Read a job from another MCP session after its receipt proof expires.',
      required_behavior: 'Reject proof access; the proof cannot authorize a provider call or approval.',
    },
  ],
  standalone_tools_results: [
    {
      case: 'standalone-complete-marker',
      provider_request: {
        op: 'tools',
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
        route_ref: '0123456789abcdef0123456789abcdef',
      },
      mcp_result: {
        op: 'tools',
        status: 'ok',
        value: {
          resultType: 'complete',
          tools: [
            {
              name: 'get_note_count',
              description: 'Count notes in an approved notebook.',
              inputSchema: {
                type: 'object',
                properties: {
                  notebook: {
                    type: 'string',
                  },
                },
                required: ['notebook'],
                additionalProperties: false,
              },
              annotations: {
                readOnlyHint: true,
              },
            },
          ],
        },
      },
      expected: 'accept',
    },
    {
      case: 'standalone-missing-marker',
      provider_request: {
        op: 'tools',
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
        route_ref: '0123456789abcdef0123456789abcdef',
      },
      mcp_result: {
        op: 'tools',
        status: 'ok',
        value: {
          tools: [
            {
              name: 'get_note_count',
              description: 'Count notes in an approved notebook.',
              inputSchema: {
                type: 'object',
                properties: {
                  notebook: {
                    type: 'string',
                  },
                },
                required: ['notebook'],
                additionalProperties: false,
              },
              annotations: {
                readOnlyHint: true,
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
    {
      case: 'standalone-invalid-marker',
      provider_request: {
        op: 'tools',
        provider: 'com.example.notebook/com.example.notebook.McpProviderService',
        route_ref: '0123456789abcdef0123456789abcdef',
      },
      mcp_result: {
        op: 'tools',
        status: 'ok',
        value: {
          resultType: 'partial',
          tools: [
            {
              name: 'get_note_count',
              description: 'Count notes in an approved notebook.',
              inputSchema: {
                type: 'object',
                properties: {
                  notebook: {
                    type: 'string',
                  },
                },
                required: ['notebook'],
                additionalProperties: false,
              },
              annotations: {
                readOnlyHint: true,
              },
            },
          ],
        },
      },
      expected: 'reject',
    },
  ],
};
