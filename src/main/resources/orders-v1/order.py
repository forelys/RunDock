from pricing import payable
from refund import refund


def settle(subtotal, coupon, returned, quantity):
    paid = payable(subtotal, coupon)
    return paid, refund(paid, returned, quantity)
