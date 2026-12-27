from order import settle


def test_coupon_cap():
    assert settle(300, 500, 0, 3) == (0, 0)


def test_partial_refund():
    assert settle(1100, 99, 2, 3) == (1001, 667)
