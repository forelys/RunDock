import json
import sys
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

scenario = sys.argv[1]
if scenario == "SLOW":
    import time
    time.sleep(12)
    scenario = "ROUND_EACH"
if scenario == "EXIT_7":
    sys.exit(7)

state = Path("/work/last-actual")
previous = state.read_text() if state.exists() else None
total = Decimal("0.10")
share = (total / 3).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
last = share if scenario == "ROUND_EACH" else total - 2 * share
amounts = [share, share, last]
actual = sum(amounts)
state.write_text(str(actual))
print(json.dumps(dict(amounts=amounts, expected=total, actual=actual,
                      previousActual=previous), default=str))
