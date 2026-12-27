from order import settle
import pytest


@pytest.mark.parametrize("args,expected", [
    ((120, 170, 1, 2), (0, 0)),
    ((900, 900, 3, 3), (0, 0)),
    ((600, 50, 1, 3), (550, 183)),
    ((320, 0, 7, 7), (320, 320)),
    ((12, 1, 3, 4), (11, 8)),
])
def test_other_orders(args, expected):
    assert settle(*args) == expected
