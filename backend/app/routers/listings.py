"""Implements authenticated listing creation, discovery, retrieval, update, and deletion routes."""

import math
import uuid
from datetime import datetime, timezone, timedelta
from decimal import Decimal

from fastapi import APIRouter, Depends, HTTPException, Query, Response, status
from sqlalchemy import and_, or_, select, update, func
from sqlalchemy.orm import Session

from app.database import get_db
from app.dependencies import get_current_user
from app.models import ChatMarketplaceOffer, Listing, PushDevice, User, InventoryRestock
from app.inventory import listing_public, parse_quantity, price_to_minor_units
from app.marketplace import expire_due_marketplace_records, notify_marketplace_changes
from app.push_notifications import notify_nearby_users
from app.schemas import ChatRequest, QuantityText, ListingAlertsResponse, ListingCreate, ListingPublic, ListingUpdate, NearbyListing, ReservationPrivatePickupPoint


router = APIRouter(prefix="/listings", tags=["listings"])
EARTH_RADIUS_METERS = 6_371_000


def distance_meters(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Calculates the great-circle distance between two latitude/longitude points."""
    lat1_rad, lat2_rad = math.radians(lat1), math.radians(lat2)
    delta_lat = math.radians(lat2 - lat1)
    delta_lon = math.radians(lon2 - lon1)
    haversine = (
        math.sin(delta_lat / 2) ** 2
        + math.cos(lat1_rad) * math.cos(lat2_rad) * math.sin(delta_lon / 2) ** 2
    )
    return 2 * EARTH_RADIUS_METERS * math.asin(math.sqrt(haversine))


@router.get("/nearby", response_model=list[NearbyListing])
def get_nearby_listings(
    latitude: float = Query(ge=-90, le=90),
    longitude: float = Query(ge=-180, le=180),
    radius_meters: int = Query(default=5_000, ge=1_000, le=20_000),
    limit: int = Query(default=100, ge=1, le=200),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[NearbyListing]:
    # Prototype implementation. Use PostGIS for indexed radius searches at scale.
    """Returns available listings within the requested radius."""
    candidates = db.scalars(
        select(Listing).where(Listing.status == "available", Listing.inventory_quantity > 0).order_by(Listing.created_at.desc())
    ).all()
    nearby: list[NearbyListing] = []
    for listing in candidates:
        distance = distance_meters(latitude, longitude, listing.latitude, listing.longitude)
        if distance <= radius_meters:
            item = listing_public(listing).model_dump()
            nearby.append(NearbyListing(**item, distance_meters=round(distance / 500) * 500))
    nearby.sort(key=lambda item: item.distance_meters)
    return nearby[:limit]


@router.get("/viewport", response_model=list[NearbyListing])
def get_listings_in_viewport(
    west: float = Query(ge=-180, le=180),
    south: float = Query(ge=-90, le=90),
    east: float = Query(ge=-180, le=180),
    north: float = Query(ge=-90, le=90),
    center_latitude: float = Query(ge=-90, le=90),
    center_longitude: float = Query(ge=-180, le=180),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[NearbyListing]:
    """Returns all available listings within the current map viewport."""
    if south > north:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
            detail="Viewport south latitude must not exceed north latitude.",
        )

    latitude_margin = 0.0037
    longitude_margin = min(180.0, latitude_margin / max(0.01, math.cos(math.radians((south + north) / 2))))
    candidate_west, candidate_east = west - longitude_margin, east + longitude_margin
    if candidate_east - candidate_west >= 360:
        longitude_filter = Listing.longitude.between(-180, 180)
    else:
        wrapped_west = ((candidate_west + 180) % 360) - 180
        wrapped_east = ((candidate_east + 180) % 360) - 180
        longitude_filter = (
            and_(Listing.longitude >= wrapped_west, Listing.longitude <= wrapped_east)
            if wrapped_west <= wrapped_east
            else or_(Listing.longitude >= wrapped_west, Listing.longitude <= wrapped_east)
        )
    candidates = db.scalars(select(Listing).where(
        Listing.status == "available",
        Listing.inventory_quantity > 0,
        Listing.latitude >= south - latitude_margin,
        Listing.latitude <= north + latitude_margin,
        longitude_filter,
    )).all()

    visible: list[NearbyListing] = []
    for listing in candidates:
        item = listing_public(listing).model_dump()
        safe_latitude, safe_longitude = item["latitude"], item["longitude"]
        if not south <= safe_latitude <= north:
            continue
        in_longitude = west <= safe_longitude <= east if west <= east else safe_longitude >= west or safe_longitude <= east
        if not in_longitude:
            continue
        distance = distance_meters(center_latitude, center_longitude, safe_latitude, safe_longitude)
        visible.append(NearbyListing(**item, distance_meters=round(distance / 500) * 500))
    visible.sort(key=lambda item: item.distance_meters)
    return visible


@router.get("/alerts", response_model=ListingAlertsResponse)
def get_item_alerts(
    latitude: float = Query(ge=-90, le=90),
    longitude: float = Query(ge=-180, le=180),
    radius_meters: int = Query(ge=1_000, le=100_000),
    since: datetime | None = Query(default=None),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ListingAlertsResponse:
    """Returns new, still-available listings from other sellers inside an alert radius."""
    checked_at = datetime.now(timezone.utc)
    filters = [Listing.status == "available", Listing.seller_id != user.id,
               Listing.inventory_quantity > Listing.reserved_quantity]
    if since is not None:
        filters.append(Listing.created_at > since)

    candidates = (
        db.scalars(select(Listing).where(*filters).order_by(Listing.created_at.desc())).all()
        if since is not None
        else []
    )
    alerts: list[NearbyListing] = []
    for listing in candidates:
        item = listing_public(listing).model_dump()
        distance = distance_meters(latitude, longitude, item["latitude"], item["longitude"])
        if distance <= radius_meters:
            alerts.append(NearbyListing(**item, distance_meters=round(distance / 500) * 500))
    return ListingAlertsResponse(listings=alerts, checked_at=checked_at)


@router.post("", response_model=ListingPublic, status_code=status.HTTP_201_CREATED)
def create_listing(
    payload: ListingCreate,
    db: Session = Depends(get_db),
    user: User = Depends(get_current_user),
) -> ListingPublic:
    """Validates, commits, and returns a new listing owned by the current user."""
    quantity = parse_quantity(payload.inventory_quantity, payload.quantity_unit)
    expected_minor = price_to_minor_units(payload.price, payload.currency_exponent)
    if payload.price_minor_units is not None and payload.price_minor_units != expected_minor:
        raise HTTPException(status_code=422, detail="Price and price_minor_units do not match")
    price_minor = payload.price_minor_units if payload.price_minor_units is not None else expected_minor
    values = payload.model_dump(exclude={"price", "price_minor_units", "inventory_quantity"})
    listing = Listing(
        **values,
        seller_id=user.id,
        price=float(Decimal(price_minor).scaleb(-payload.currency_exponent)),
        price_minor_units=price_minor,
        inventory_quantity=quantity,
        reserved_quantity=Decimal("0"),
    )
    db.add(listing)
    db.commit()
    db.refresh(listing)
    devices = db.scalars(select(PushDevice)).all()
    notify_nearby_users(listing, user, devices)
    return listing_public(listing, private=True)


@router.get("/mine", response_model=list[ListingPublic])
def get_my_listings(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[ListingPublic]:
    """Returns the authenticated seller's listings, newest first."""
    rows = db.scalars(
        select(Listing)
        .where(Listing.seller_id == user.id)
        .order_by(Listing.created_at.desc())
    ).all()
    return [listing_public(listing, private=True) for listing in rows]


@router.get("/{listing_id}", response_model=ListingPublic)
def get_listing(
    listing_id: str,
    db: Session = Depends(get_db),
    user: User = Depends(get_current_user),
) -> ListingPublic:
    """Returns one listing by identifier or reports that it does not exist."""
    listing = db.get(Listing, listing_id)
    if listing is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Listing not found")
    changes = expire_due_marketplace_records(db, listing_id=listing_id)
    if changes:
        db.commit()
        notify_marketplace_changes(db, changes)
        db.refresh(listing)
    return listing_public(listing, private=listing.seller_id == user.id)


@router.get("/{listing_id}/private-pickup-point", response_model=ReservationPrivatePickupPoint)
def get_private_pickup_point(
    listing_id: str,
    db: Session = Depends(get_db),
    user: User = Depends(get_current_user),
) -> ReservationPrivatePickupPoint:
    """Returns saved exact coordinates only to the seller who owns this listing."""
    listing = db.get(Listing, listing_id)
    if listing is None:
        raise HTTPException(status_code=404, detail="Listing not found")
    if listing.seller_id != user.id:
        raise HTTPException(status_code=403, detail="Only the seller may access this private pickup point")
    return ReservationPrivatePickupPoint(
        latitude=listing.latitude, longitude=listing.longitude, pickup_area=listing.pickup_area,
    )


@router.patch("/{listing_id}", response_model=ListingPublic)
def update_listing(
    listing_id: str,
    payload: ListingUpdate,
    db: Session = Depends(get_db),
    user: User = Depends(get_current_user),
) -> ListingPublic:
    """Applies allowed changes to a listing owned by the current user."""
    listing = db.get(Listing, listing_id)
    if listing is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Listing not found")
    if listing.seller_id != user.id:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Only the seller can edit this listing")
    changes = payload.model_dump(exclude_unset=True)
    new_currency = changes.get("currency_code", listing.currency_code or "INR")
    new_exponent = changes.get("currency_exponent", listing.currency_exponent or 2)
    if "price_minor_units" in changes:
        new_price_minor = changes["price_minor_units"]
        if "price" in changes and price_to_minor_units(changes["price"], new_exponent) != new_price_minor:
            raise HTTPException(status_code=422, detail="Price and price_minor_units do not match")
    elif any(key in changes for key in ("price", "currency_code", "currency_exponent")):
        old_major = Decimal(str(listing.price)) if listing.price_minor_units is None else Decimal(listing.price_minor_units).scaleb(-(listing.currency_exponent or 2))
        new_price_minor = price_to_minor_units(changes.get("price", old_major), new_exponent)
    else:
        new_price_minor = listing.price_minor_units
    new_unit = changes.get("quantity_unit", listing.quantity_unit or "piece")
    quantity_changed = "inventory_quantity" in changes or "quantity_unit" in changes
    new_quantity = parse_quantity(changes.get("inventory_quantity", listing.inventory_quantity), new_unit) if quantity_changed else listing.inventory_quantity
    if quantity_changed and new_quantity < Decimal(listing.reserved_quantity or 0):
        raise HTTPException(status_code=409, detail="Inventory cannot be reduced below active reservations")
    if "quantity_unit" in changes and new_unit != listing.quantity_unit and Decimal(listing.reserved_quantity or 0) > 0:
        raise HTTPException(status_code=409, detail="Quantity unit cannot change while a reservation is active")
    if "quantity_unit" in changes and new_unit != listing.quantity_unit:
        if Decimal(listing.sold_quantity or 0) > 0:
            raise HTTPException(409, "Create a new listing to change units after sales")
        pending_offer = db.scalar(select(ChatMarketplaceOffer.id).where(
            ChatMarketplaceOffer.listing_id == listing_id,
            ChatMarketplaceOffer.status == "PENDING",
        ))
        if pending_offer:
            raise HTTPException(status_code=409, detail="Quantity unit cannot change while an offer is pending")
    if changes.get("status") == "sold" and Decimal(listing.reserved_quantity or 0) > 0:
        raise HTTPException(status_code=409, detail="Cancel active reservations before marking this listing sold")

    values = {key: value for key, value in changes.items() if key not in {
        "price", "price_minor_units", "currency_code", "currency_exponent", "inventory_quantity", "quantity_unit"
    }}
    values.update(
        currency_code=new_currency,
        currency_exponent=new_exponent,
        price_minor_units=new_price_minor,
        price=float(Decimal(new_price_minor).scaleb(-new_exponent)) if new_price_minor is not None else listing.price,
    )
    if quantity_changed:
        values.update(inventory_quantity=new_quantity, quantity_unit=new_unit)
    conditions = [Listing.id == listing_id, Listing.seller_id == user.id, Listing.inventory_version == listing.inventory_version]
    if quantity_changed:
        conditions.append(Listing.reserved_quantity <= new_quantity)
    if "quantity_unit" in changes and new_unit != listing.quantity_unit:
        conditions.append(Listing.reserved_quantity == 0)
        conditions.append(Listing.sold_quantity == 0)
    if changes.get("status") == "sold":
        conditions.append(Listing.reserved_quantity == 0)
    result = db.execute(update(Listing).where(*conditions).values(**values, inventory_version=Listing.inventory_version + 1))
    if result.rowcount != 1:
        db.rollback()
        raise HTTPException(status_code=409, detail="Listing inventory changed; refresh and try again")
    db.commit()
    db.refresh(listing)
    return listing_public(listing, private=True)


@router.delete("/{listing_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_listing(
    listing_id: str,
    db: Session = Depends(get_db),
    user: User = Depends(get_current_user),
) -> Response:
    """Deletes a listing owned by the current user."""
    listing = db.get(Listing, listing_id)
    if listing is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Listing not found")
    if listing.seller_id != user.id:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Only the seller can delete this listing")
    from app.models import ProductReservation, InventoryRestock
    if (db.scalar(select(ProductReservation.id).where(ProductReservation.listing_id == listing_id).limit(1)) or
            db.scalar(select(InventoryRestock.id).where(InventoryRestock.listing_id == listing_id).limit(1))):
        if Decimal(listing.reserved_quantity or 0) > 0:
            raise HTTPException(409, "Resolve active reservations before removing this listing")
        hidden = db.execute(update(Listing).where(Listing.id == listing_id, Listing.reserved_quantity == 0)
            .values(status="sold", inventory_version=Listing.inventory_version + 1))
        if hidden.rowcount != 1:
            raise HTTPException(409, "Inventory changed; refresh before removing this listing")
        db.commit()
        return Response(status_code=status.HTTP_204_NO_CONTENT)
    result = db.execute(
        Listing.__table__.delete().where(
            Listing.id == listing_id,
            Listing.seller_id == user.id,
            Listing.reserved_quantity == 0,
        )
    )
    if result.rowcount != 1:
        db.rollback()
        raise HTTPException(status_code=409, detail="Cancel active reservations before deleting this listing")
    db.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)



class RestockRequest(ChatRequest):
    idempotency_key: str
    quantity: QuantityText

@router.post("/{listing_id}/restock", response_model=ListingPublic)
def restock_listing(listing_id: str, payload: RestockRequest, user: User = Depends(get_current_user),
                    db: Session = Depends(get_db)) -> ListingPublic:
    try:
        key = str(uuid.UUID(payload.idempotency_key))
    except ValueError:
        raise HTTPException(422, "Idempotency key must be a UUID") from None
    locked = db.execute(update(Listing).where(Listing.id == listing_id, Listing.seller_id == user.id)
        .values(inventory_version=Listing.inventory_version).execution_options(synchronize_session=False))
    if locked.rowcount != 1:
        raise HTTPException(404, "Listing not found")
    db.expire_all()
    listing = db.get(Listing, listing_id)
    quantity = parse_quantity(payload.quantity, listing.quantity_unit)
    previous = db.scalar(select(InventoryRestock).where(InventoryRestock.seller_id == user.id,
                                                       InventoryRestock.idempotency_key == key))
    if previous:
        if previous.listing_id != listing_id or previous.quantity != quantity:
            raise HTTPException(409, "Idempotency key was already used for another restock")
        return listing_public(listing, private=True)
    recent = db.scalar(select(func.count()).select_from(InventoryRestock).where(InventoryRestock.seller_id == user.id,
        InventoryRestock.created_at >= datetime.now(timezone.utc) - timedelta(minutes=1))) or 0
    if recent >= 20:
        raise HTTPException(429, "Too many inventory changes", headers={"Retry-After": "60"})
    if listing.inventory_quantity + quantity > Decimal("100000000000000"):
        raise HTTPException(422, "Inventory exceeds the supported quantity")
    listing.inventory_quantity += quantity
    listing.inventory_version += 1
    listing.status = "available"
    listing.updated_at = datetime.now(timezone.utc)
    db.add(InventoryRestock(listing_id=listing.id, seller_id=user.id, quantity=quantity, idempotency_key=key))
    db.commit()
    db.refresh(listing)
    return listing_public(listing, private=True)
