#!/usr/bin/env python3
"""Synthetic guide copy/resource contract; no Android rendering, network or device.

Run directly, or use --revision HEAD to check the unchanged parent resources.
This models default resource fallback and positional string substitution only.
"""
import argparse
from pathlib import Path
import re
import subprocess
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
GUIDE = "app/src/main/java/dev/aicore/app/phone/PhoneTunnelProviderGuide.kt"
RESOURCE = "app/src/main/res/{}/phone_tunnel_provider_guide.xml"
PREFIX = "rc_tunnel_guide_cloudflare_"
REVISION = None


def read(path):
    if REVISION:
        return subprocess.check_output(
            ["git", "show", f"{REVISION}:{path}"], cwd=ROOT, text=True
        )
    return (ROOT / path).read_text()


def strings(qualifier):
    return {item.attrib["name"]: "".join(item.itertext())
            for item in ET.fromstring(read(RESOURCE.format(qualifier)))}


def steps():
    section = read(GUIDE).split("private val cloudflareGuide = listOf(", 1)[1]
    section = section.split("private val TunnelProvider.guideSteps", 1)[0]
    return re.findall(r"GuideStep\(R.string.(\w+)", section)


def copy_for(qualifier, port):
    resolved = strings("values")
    if qualifier != "values":
        resolved.update(strings(qualifier))
    origin = f"http://127.0.0.1:{port}"
    host = origin.removeprefix("http://")
    return [resolved[key].replace("%1$s", origin).replace("%2$s", host)
            for key in steps()]


class TemporaryCloudflareGuideTest(unittest.TestCase):
    def test_trial_scope_and_cleanup_are_in_the_shared_step_order(self):
        order = steps()
        self.assertEqual(PREFIX + "temporary", order[0])
        self.assertEqual(PREFIX + "cleanup", order[-1])
        self.assertLess(order.index(PREFIX + "plugin"), order.index(PREFIX + "cleanup"))
        text = "\n".join(copy_for("values", 18766))
        for requirement in ("dedicated named tunnel", "unused hostname", "domain on Cloudflare",
                            "do not expire automatically", "does not create accountless Quick Tunnel URLs",
                            "Stop the session", "trial plugin", "trial DNS record",
                            "Remove saved Cloudflare connection", "Local removal does not delete",
                            "revoke the connector token", "Remove only resources created for this trial"):
            with self.subTest(requirement=requirement):
                self.assertIn(requirement, text)

    def test_existing_setup_stays_complete_without_new_fields(self):
        text = "\n".join(copy_for("values", 18766))
        for requirement in ("remotely managed", "copy only the token", "leave Path empty",
                            "HTTP Host Header", "/mcp", "/.well-known", "/oauth",
                            "Never route the device pairing port", "Public HTTPS origin",
                            "Owner login key", "draft until Apply", "applied MCP server URL",
                            "advanced client ID and secret unset", "approve the connection",
                            "select it in your chat"):
            with self.subTest(requirement=requirement):
                self.assertIn(requirement, text)

    def test_qa_route_uses_existing_parameter_source_not_pair_or_production_port(self):
        build = read("app/build.gradle.kts")
        qa = build.split('create("uiQa")', 1)[1].split('create("privateQa")', 1)[0]
        ports = dict(re.findall(r'buildConfigField\("int", "(PHONE_\w+_PORT)", "(\d+)"\)', qa))
        mcp, pair = ports["PHONE_MCP_PORT"], ports["PHONE_PAIR_PORT"]
        route = strings("values")[PREFIX + "route"]
        self.assertIn("%1$s", route)
        self.assertIn("%2$s", route)
        self.assertNotRegex(route, r"127\.0\.0\.1:\d+")
        source = read(GUIDE)
        self.assertIn("PhoneRuntimeEndpoints.current.mcpOrigin,", source)
        self.assertIn('PhoneRuntimeEndpoints.current.mcpOrigin.removePrefix("http://")', source)
        self.assertNotIn("PhoneRuntimeEndpoints.current.pairOrigin", source)
        text = "\n".join(copy_for("values", mcp))
        self.assertIn(f"Service URL http://127.0.0.1:{mcp}", text)
        self.assertIn(f"HTTP Host Header to 127.0.0.1:{mcp}", text)
        self.assertNotIn(f"127.0.0.1:{pair}", text)
        self.assertNotIn("127.0.0.1:8766", text)

    def test_existing_translations_resolve_new_steps_through_default_fallback(self):
        default = strings("values")
        for qualifier in ("values-ar", "values-ja", "values-zh-rCN", "values-zh-rTW"):
            with self.subTest(locale=qualifier):
                local = strings(qualifier)
                rendered_copy = copy_for(qualifier, 18766)
                for suffix in ("temporary", "cleanup"):
                    key = PREFIX + suffix
                    self.assertIn(key, steps())
                    expected = local.get(key, default[key])
                    self.assertIn(expected, rendered_copy)
                self.assertIn("127.0.0.1:18766", "\n".join(rendered_copy))
                self.assertNotRegex("\n".join(rendered_copy), r"%[12]\$s")

    def test_inline_and_scrollable_sheet_keep_the_same_guide(self):
        source = read(GUIDE)
        activity = read("app/src/main/java/dev/aicore/app/phone/PhoneActivity.kt")
        self.assertIn("providerGuide = PhoneTunnelProviderGuide(this, style)", activity)
        self.assertIn("PhoneTunnelProviderGuide(anchor.context, style, dialog.contentContext)", source)
        self.assertIn("content.bind(provider.guideSteps.map", source)
        self.assertIn("guide.bind(provider)", source)
        self.assertIn("scrollable = true", source)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--revision", help="Read inputs at a git revision, without checkout or edits")
    args = parser.parse_args()
    REVISION = args.revision
    unittest.main(argv=[__file__], verbosity=2)
