package app.smallthingz.injector

/**
 * The caller supplies the approved generation and its stale, recorded session nonce after
 * ruling out a live supervisor and recovery intent.
 */
internal object BatteryRestorationInspection {
    private val uuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    private const val firmware = "Redmi/amethyst_in/amethyst:16/BP2A.250605.031.A3/OS3.0.303.0.WOPINXM:user/release-keys"
    private const val battery = "/sys/devices/platform/soc/soc:qcom,pmic_glink/soc:qcom,pmic_glink:qcom,battery_charger/power_supply/battery"
    private const val controllerNode = "/sys/class/qcom-battery/input_suspend"

    fun supports(plugin: InstalledPlugin): Boolean = supports(plugin.manifest)

    fun supports(manifest: PluginManifest): Boolean {
        val hook = when (manifest.runtime) {
            "shell" -> "hook.sh"
            "binary" -> "native-charge"
            else -> return false
        }
        return manifest.id == "battery-charge-limit" && manifest.backend == "root" &&
            manifest.hooks.inspect == null && manifest.session == PluginSessionSpec("stdin-lease-v1", hook)
    }

    fun supportsNewBoot(plugin: InstalledPlugin): Boolean = with(plugin.manifest) {
        supportsBatteryRestorationVerification(this) && runtime == "binary" &&
            hooks.inspect == "native-charge" && hooks.disable == "native-charge"
    }

    fun script(plugin: InstalledPlugin, nonce: String, newBoot: Boolean = false): String {
        require(if (newBoot) supportsNewBoot(plugin) else supports(plugin))
        val installation = plugin.installationId
        val stateId = plugin.stateDirectory.name
        require(uuid.matches(installation) && uuid.matches(stateId) && uuid.matches(nonce))

        return """
            export LC_ALL=C
            set -f
            regular() { [ -f "${'$'}1" ] && [ ! -L "${'$'}1" ]; }
            absent() { [ ! -e "${'$'}1" ] && [ ! -L "${'$'}1" ]; }
            trusted() {
                metadata=${'$'}(stat -c '%u:%a' "${'$'}1") || return 1
                case "${'$'}metadata" in 0:[0-7][0145][0145]) return 0 ;; *) return 1 ;; esac
            }
            valid_uuid() {
                [ "${'$'}{#1}" = 36 ] && printf '%s\n' "${'$'}1" | grep -Eq '^${uuid.pattern}$'
            }

            receipt_session() {
                absent "${'$'}1" && return 0
                regular "${'$'}1" && trusted "${'$'}1" || return 1
                size=${'$'}(stat -c '%s' "${'$'}1") || return 1
                [ "${'$'}size" -le 4096 ] || return 1
                sed -n "${'$'}{2}p" "${'$'}1"
            }

            matches_line() {
                printf '%s\n' "${'$'}2" | cmp -s - "${'$'}1" || printf '%s' "${'$'}2" | cmp -s - "${'$'}1"
            }

            is_percent() {
                case "${'$'}1" in [0-9]|[1-9][0-9]|100) return 0 ;; *) return 1 ;; esac
            }

            read_percent() (
                regular "${'$'}1" || exit 1
                value=${'$'}(head -c 4 "${'$'}1") || exit 1
                is_percent "${'$'}value" && matches_line "${'$'}1" "${'$'}value" || exit 1
                printf '%s\n' "${'$'}value"
            )

            threshold_supply() (
                set +f
                supply=
                # Match the legacy writer's unique resolved battery selection.
                for entry in /sys/class/power_supply/*; do
                    [ -d "${'$'}entry" ] && regular "${'$'}entry/type" && matches_line "${'$'}entry/type" Battery || continue
                    absent "${'$'}entry/charge_control_end_threshold" && continue
                    resolved=${'$'}(readlink -f "${'$'}entry") || exit 1
                    case "${'$'}resolved" in /sys/devices/*) ;; *) exit 1 ;; esac
                    [ -z "${'$'}supply" ] || [ "${'$'}supply" = "${'$'}resolved" ] || exit 1
                    supply=${'$'}resolved
                done
                [ -n "${'$'}supply" ] && printf '%s\n' "${'$'}supply"
            )

            inspect_threshold() (
                receipt="${'$'}1"
                firmware=${'$'}(getprop ro.build.fingerprint) && [ -n "${'$'}firmware" ] || exit 1
                supply=${'$'}(threshold_supply) || exit 1
                end="${'$'}supply/charge_control_end_threshold"
                start="${'$'}supply/charge_control_start_threshold"
                actual_end=${'$'}(read_percent "${'$'}end") || exit 1
                mode=${'$'}(stat -c '%a' "${'$'}end") || exit 1
                case "${'$'}mode" in *[2367][0-7][0-7]) ;; *) exit 1 ;; esac
                layout=end
                actual_start=-
                if ! absent "${'$'}start"; then
                    actual_start=${'$'}(read_percent "${'$'}start") && [ "${'$'}actual_start" -le "${'$'}actual_end" ] || exit 1
                    mode=${'$'}(stat -c '%a' "${'$'}start") || exit 1
                    case "${'$'}mode" in *[2367][0-7][0-7]) layout=paired ;; *) layout=fixed ;; esac
                fi
                original_start=${'$'}(sed -n '6p' "${'$'}receipt") || exit 1
                original_end=${'$'}(sed -n '7p' "${'$'}receipt") || exit 1
                is_percent "${'$'}original_end" || exit 1
                if [ "${'$'}layout" != end ]; then
                    is_percent "${'$'}original_start" && [ "${'$'}original_start" -le "${'$'}original_end" ] || exit 1
                else
                    [ "${'$'}original_start" = - ] || exit 1
                fi
                launch=${'$'}(tail -n 1 "${'$'}receipt") && valid_uuid "${'$'}launch" || exit 1
                # The legacy writer binds its proof to firmware, resolved supply, and layout.
                printf '%s\n' 2 "${'$'}firmware" "${'$'}supply" "${'$'}layout" stopping "${'$'}original_start" "${'$'}original_end" \
                    "${'$'}original_start" "${'$'}original_end" - - '$nonce' "${'$'}launch" |
                    cmp -s - "${'$'}receipt" || exit 1
                [ "${'$'}(threshold_supply)" = "${'$'}supply" ] || exit 1
                [ "${'$'}actual_start/${'$'}actual_end" = "${'$'}original_start/${'$'}original_end" ] || exit 42
            )

            inspect_suspend() (
                receipt="${'$'}1"
                firmware='$firmware'
                battery='$battery'
                node='$controllerNode'
                regular "${'$'}node" || exit 1
                controller=${'$'}(readlink -f "${'$'}node") || exit 1
                case "${'$'}controller" in
                    "${'$'}node"|/sys/devices/*/input_suspend) ;;
                    *) exit 1 ;;
                esac
                launch=${'$'}(tail -n 1 "${'$'}receipt") || exit 1
                valid_uuid "${'$'}launch" || exit 1
                IFS= read -r boot < /proc/sys/kernel/random/boot_id && valid_uuid "${'$'}boot" || exit 1
                matches_line /proc/sys/kernel/random/boot_id "${'$'}boot" || exit 1
                if $newBoot; then
                    # A previous boot cannot transfer controller ownership. Check its
                    # completed receipt and launch identity before reading today's baseline.
                    prior=${'$'}(sed -n '3p' "${'$'}receipt") || exit 1
                    valid_uuid "${'$'}prior" && [ "${'$'}prior" != "${'$'}boot" ] || exit 1
                    owner="${'$'}state/input-suspend-owner"
                    regular "${'$'}owner" && trusted "${'$'}owner" || exit 1
                    [ "${'$'}(stat -c '%s' "${'$'}owner")" = 36 ] || exit 1
                    printf '%s' "${'$'}launch" | cmp -s - "${'$'}owner" || exit 1
                    boot="${'$'}prior"
                fi
                # Compare the exact writer format, including the final newline.
                printf '%s\n' 1 "${'$'}firmware" "${'$'}boot" "${'$'}battery" "${'$'}controller" '$nonce' 0 - "${'$'}launch" |
                    cmp -s - "${'$'}receipt" || exit 1

                live_firmware=${'$'}(getprop ro.build.fingerprint) || exit 1
                [ "${'$'}live_firmware" = "${'$'}firmware" ] &&
                    [ "${'$'}(readlink -f /sys/class/power_supply/battery)" = "${'$'}battery" ] &&
                    regular "${'$'}battery/type" || exit 1
                matches_line "${'$'}battery/type" Battery || exit 1

                # Bound the read and preserve exact bytes, including any extra newlines or NULs.
                regular "${'$'}controller" || exit 1
                live=${'$'}(od -An -tx1 -N 3 "${'$'}controller") || exit 1
                regular "${'$'}node" && [ "${'$'}(readlink -f "${'$'}node")" = "${'$'}controller" ] || exit 1
                set -- ${'$'}live
                case "${'$'}*" in
                    '30'|'30 0a') exit 0 ;;
                    '31'|'31 0a') exit 42 ;;
                    *) exit 1 ;;
                esac
            )

            inspect() (
                [ "${'$'}(id -u)" = 0 ] || exit 1
                home=/data/local/injector-$stateId
                installation="${'$'}home/$installation"
                state="${'$'}home/state"
                for dir in "${'$'}home" "${'$'}installation" "${'$'}state"; do
                    [ -d "${'$'}dir" ] && [ ! -L "${'$'}dir" ] && [ "${'$'}(readlink -f "${'$'}dir")" = "${'$'}dir" ] &&
                        trusted "${'$'}dir" || exit 1
                done
                [ -r "${'$'}state" ] && [ -x "${'$'}state" ] || exit 1

                # Use the same lock as the writers, without creating or truncating it.
                lock="${'$'}state/threshold-lock"
                regular "${'$'}lock" && trusted "${'$'}lock" || exit 1
                exec 9< "${'$'}lock"
                flock -s -n 9 9<&9 || exit 1
                held=${'$'}(stat -Lc '%d:%i' /proc/self/fd/9 9<&9) || exit 1
                regular "${'$'}lock" && [ "${'$'}(stat -c '%d:%i' "${'$'}lock")" = "${'$'}held" ] || exit 1

                for name in threshold-state threshold-state.new input-suspend-state input-suspend-state.new \
                    input-suspend-owner.new native-threshold-state native-threshold-state.new; do
                    absent "${'$'}state/${'$'}name" || exit 1
                done
                [ ! -L "${'$'}state/input-suspend-owner" ] || exit 1

                suspend_receipt="${'$'}state/input-suspend-restored"
                suspend_session=${'$'}(receipt_session "${'$'}suspend_receipt" 6) || exit 1
                threshold_receipt="${'$'}state/threshold-restored"
                threshold_session=
                if ${plugin.manifest.runtime == "shell"}; then
                    threshold_session=${'$'}(receipt_session "${'$'}threshold_receipt" 12) || exit 1
                fi
                if [ "${'$'}suspend_session" = '$nonce' ]; then
                    [ "${'$'}threshold_session" != '$nonce' ] || exit 1
                    inspect_suspend "${'$'}suspend_receipt"
                elif [ "${'$'}threshold_session" = '$nonce' ]; then
                    inspect_threshold "${'$'}threshold_receipt"
                else
                    exit 1
                fi
            )

            inspect 2>/dev/null
            case "${'$'}?" in
                0) result=${if (newBoot) "NEW_BOOT_BASELINE" else "RESTORED"} ;;
                42) result=EXTERNALLY_CHANGED ;;
                *) result=UNREADABLE ;;
            esac
            printf 'INSPECTED %s %s\n' '$nonce' "${'$'}result"
        """.trimIndent()
    }
}
