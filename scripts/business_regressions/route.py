"""Check the active route of a fresh order on the standard test installation."""


def check_standard_route(codes):
    expected = [f"FORGEFLOW-N{number:03d}" for number in (1, 2, 5, 8, 9, 11, 13, 14, 15, 16, 17, 20, 21)]
    assert codes.split(",") == expected, f"Unexpected production route: {codes}"
