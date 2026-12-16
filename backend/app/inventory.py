"""Exact inventory and money helpers shared by listing and marketplace APIs."""

from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
import hashlib
import math

from fastapi import HTTPException

from app.models import Listing
from app.schemas import ListingPublic


UNIT_PRECISION = {
    "piece": 0,
    "pack": 0,
    "kg": 3,
    "g": 3,
    "litre": 3,
    "ml": 3,
}
MAX_SIGNED_BIGINT = 9_223_372_036_854_775_807


def parse_quantity(value: str | Decimal, unit: str) -> Decimal:
    """Validates a finite positive quantity against the listing unit's allowed precision."""
    precision = UNIT_PRECISION.get(unit)
    if precision is None:
        raise HTTPException(status_code=422, detail="Unsupported quantity unit")
    try:
        quantity = Decimal(value)
    except (InvalidOperation, TypeError, ValueError):
        raise HTTPException(status_code=422, detail="Invalid quantity") from None
    if not quantity.is_finite() or quantity <= 0:
        raise HTTPException(status_code=422, detail="Quantity must be greater than zero")
    normalized = quantity.quantize(Decimal(1).scaleb(-precision))
    if normalized != quantity:
        raise HTTPException(status_code=422, detail=f"{unit} quantities allow at most {precision} decimal places")
    return normalized


def price_to_minor_units(price: Decimal, exponent: int) -> int:
    """Converts an exact major-unit amount to minor units, rejecting unrepresentable precision."""
    scale = Decimal(10) ** exponent
    minor = price * scale
    if not minor.is_finite() or minor != minor.to_integral_value():
        raise HTTPException(status_code=422, detail="Price has more precision than its currency supports")
    return int(minor)


def calculated_total_minor(unit_price_minor: int, quantity: Decimal) -> int:
    """Calculates a total in integer minor units with explicit half-up currency rounding."""
    total = int((Decimal(unit_price_minor) * quantity).quantize(Decimal("1"), rounding=ROUND_HALF_UP))
    if total > MAX_SIGNED_BIGINT:
        raise HTTPException(status_code=422, detail="Calculated listing total exceeds the supported amount")
    return total


def available_quantity(listing: Listing) -> Decimal:
    """Returns total unsold inventory minus the transactionally maintained active hold counter."""
    total = Decimal(listing.inventory_quantity or 0)
    reserved = Decimal(listing.reserved_quantity or 0)
    return max(total - reserved, Decimal("0"))


def public_status(listing: Listing) -> str:
    """Distinguishes held and empty stock from permanently sold listings."""
    if listing.status == "sold" or Decimal(listing.inventory_quantity or 0) <= 0:
        return "sold"
    if listing.status == "reserved":
        return "reserved"
    if available_quantity(listing) <= 0:
        return "reserved" if Decimal(listing.reserved_quantity or 0) > 0 else "unavailable"
    return "available"


def decimal_text(value: Decimal | int | str) -> str:
    """Serializes decimal quantities without binary floating-point conversion."""
    rendered = format(Decimal(value), "f")
    return rendered.rstrip("0").rstrip(".") if "." in rendered else rendered


def listing_public(listing: Listing, *, private: bool = False) -> ListingPublic:
    """Builds a response with one authoritative total and its derived public availability."""
    quantity = Decimal(listing.inventory_quantity or 0)
    reserved = Decimal(listing.reserved_quantity or 0)
    exponent = listing.currency_exponent if listing.currency_exponent is not None else 2
    price_minor = listing.price_minor_units
    if price_minor is None:
        price_minor = price_to_minor_units(Decimal(str(listing.price)), exponent)
    price_value = Decimal(price_minor).scaleb(-exponent)
    # Repeatable displacement keeps public map pins approximate while the saved
    # private pickup point is only returned to its owner on a seller-only route.
    digest = hashlib.sha256(listing.id.encode("utf-8")).digest()
    north_m = (int.from_bytes(digest[:4], "big") / 0xFFFFFFFF - 0.5) * 800
    east_m = (int.from_bytes(digest[4:8], "big") / 0xFFFFFFFF - 0.5) * 800
    safe_latitude = max(-89.999, min(89.999, listing.latitude + north_m / 111_320))
    cosine = max(0.01, math.cos(math.radians(safe_latitude)))
    safe_longitude = ((listing.longitude + east_m / (111_320 * cosine) + 180) % 360) - 180
    return ListingPublic(
        id=listing.id,
        seller_id=listing.seller_id,
        title=listing.title,
        description=listing.description,
        category=listing.category,
        price=float(price_value),
        price_minor_units=int(price_minor),
        currency_code=listing.currency_code or "INR",
        currency_exponent=exponent,
        inventory_quantity=decimal_text(quantity),
        sold_quantity=decimal_text(listing.sold_quantity or 0),
        availability=("inactive" if listing.status != "available" else "sold_out" if quantity <= 0 else
                      "fully_reserved" if quantity <= reserved else "partially_reserved" if reserved > 0 else "available"),
        reserved_quantity=decimal_text(reserved),
        available_quantity=decimal_text(max(quantity - reserved, Decimal("0"))),
        quantity_unit=listing.quantity_unit or "piece",
        photo_urls=listing.photo_urls,
        pickup_area=listing.pickup_area if private else "",
        latitude=listing.latitude if private else round(safe_latitude, 5),
        longitude=listing.longitude if private else round(safe_longitude, 5),
        status=public_status(listing),
        created_at=listing.created_at,
        updated_at=listing.updated_at,
    )
