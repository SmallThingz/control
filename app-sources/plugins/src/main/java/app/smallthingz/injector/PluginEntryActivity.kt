package app.smallthingz.injector

/**
 * Explicit host entry, sharing Main's admission and lifecycle guards.
 * The embedding manifest must declare this nonexported, in the main process, with the
 * host task affinity and default (standard) launch mode. Entry intents carry no flags.
 */
class PluginEntryActivity : MainActivity()
