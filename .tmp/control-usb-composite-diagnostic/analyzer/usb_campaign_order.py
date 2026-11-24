"""Separate root-requested USB schedule; legacy recorder ordering is untouched."""
ORDER = "control-usb-full-first-v1"


def registration():
    slots = [dict(sequence=i, mode="perf-record", pair_index=0, role=role)
             for i, role in enumerate(("baseline", "candidate"))]
    for pair in range(5):
        roles = ("candidate", "baseline") if pair % 2 == 0 else ("baseline", "candidate")
        for role in roles:
            slots.append(dict(sequence=len(slots), mode="perf-active", pair_index=pair, role=role))
    return dict(schema="control-usb-campaign-order-registration-v1", campaign_order=ORDER, slots=slots)
