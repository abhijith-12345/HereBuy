"""Creates the SQLAlchemy engine/session and applies safe development schema updates."""

from pathlib import Path
import re

from sqlalchemy import create_engine, event, inspect, text
from sqlalchemy.orm import DeclarativeBase, sessionmaker

from app.config import DATABASE_URL


if DATABASE_URL.startswith("sqlite:"):
    Path(DATABASE_URL.removeprefix("sqlite:///" )).parent.mkdir(parents=True, exist_ok=True)
    engine = create_engine(
        DATABASE_URL,
        connect_args={"check_same_thread": False},
    )

    @event.listens_for(engine, "connect")
    def enable_sqlite_constraints(connection, _):
        connection.execute("PRAGMA foreign_keys=ON")
        connection.execute("PRAGMA busy_timeout=5000")
else:
    engine = create_engine(DATABASE_URL, pool_pre_ping=True)


class Base(DeclarativeBase):
    """Represents Base in the backend."""
    pass


SessionLocal = sessionmaker(bind=engine, autoflush=False, autocommit=False)


def prepare_development_schema() -> None:
    """Applies safe startup schema adjustments for the configured database."""
    if DATABASE_URL.startswith("sqlite:"):
        inspector = inspect(engine)
        if "users" not in inspector.get_table_names():
            return

        columns = {column["name"]: column for column in inspector.get_columns("users")}
        needs_rebuild = (
            "phone_number" not in columns
            or "username" not in columns
            or columns.get("phone_number", {}).get("nullable") is False
        )
        if needs_rebuild:
            # Rebuild to make phone optional without losing existing users or listings.
            raw = engine.raw_connection()
            try:
                cursor = raw.cursor()
                cursor.execute("PRAGMA foreign_keys=OFF")
                cursor.execute("BEGIN IMMEDIATE")
                current = {row[1] for row in cursor.execute("PRAGMA table_info(users)").fetchall()}
                username = "username" if "username" in current else "NULL"
                phone = "phone_number" if "phone_number" in current else "NULL"
                email = "email" if "email" in current else "NULL"
                cursor.execute("""
                    CREATE TABLE users_new (
                        id VARCHAR(36) NOT NULL PRIMARY KEY,
                        username VARCHAR(32),
                        phone_number VARCHAR(16),
                        email VARCHAR(320),
                        display_name VARCHAR(80) NOT NULL,
                        password_hash VARCHAR(512) NOT NULL,
                        created_at DATETIME NOT NULL
                    )
                """)
                cursor.execute(f"""
                    INSERT INTO users_new (id, username, phone_number, email, display_name, password_hash, created_at)
                    SELECT id, {username}, {phone}, {email}, display_name, password_hash, created_at FROM users
                """)
                cursor.execute("DROP TABLE users")
                cursor.execute("ALTER TABLE users_new RENAME TO users")
                raw.commit()
            except Exception:
                raw.rollback()
                raise
            finally:
                raw.cursor().execute("PRAGMA foreign_keys=ON")
                raw.close()
        # Ensure legacy schemas also have the lookup/uniqueness indexes expected by the model.
        with engine.begin() as connection:
            connection.execute(text("CREATE UNIQUE INDEX IF NOT EXISTS ix_users_username ON users (username)"))
            connection.execute(text("CREATE UNIQUE INDEX IF NOT EXISTS ix_users_phone_number ON users (phone_number)"))
            connection.execute(text("CREATE UNIQUE INDEX IF NOT EXISTS ix_users_email ON users (email)"))
        if "signup_verifications" in inspect(engine).get_table_names():
            challenge_columns = {column["name"] for column in inspect(engine).get_columns("signup_verifications")}
            if "resend_count" not in challenge_columns:
                with engine.begin() as connection:
                    connection.execute(text(
                        "ALTER TABLE signup_verifications ADD COLUMN resend_count INTEGER NOT NULL DEFAULT 0"
                    ))
            with engine.begin() as connection:
                connection.execute(text(
                    "CREATE UNIQUE INDEX IF NOT EXISTS uq_signup_verifications_email ON signup_verifications (email)"
                ))
                connection.execute(text(
                    "CREATE UNIQUE INDEX IF NOT EXISTS uq_signup_verifications_username ON signup_verifications (username)"
                ))
        return

    # PostgreSQL production/deployment schema migration.
    if "users" not in inspect(engine).get_table_names():
        return
    with engine.begin() as connection:
        connection.execute(text("ALTER TABLE users ADD COLUMN IF NOT EXISTS username VARCHAR(32)"))
        connection.execute(text("ALTER TABLE users ALTER COLUMN phone_number DROP NOT NULL"))
        connection.execute(text("CREATE UNIQUE INDEX IF NOT EXISTS ix_users_username ON users (username)"))
        connection.execute(text("CREATE UNIQUE INDEX IF NOT EXISTS ix_users_phone_number ON users (phone_number)"))
        connection.execute(text("CREATE UNIQUE INDEX IF NOT EXISTS ix_users_email ON users (email)"))
        if "signup_verifications" in inspect(engine).get_table_names():
            challenge_columns = {column["name"] for column in inspect(engine).get_columns("signup_verifications")}
            if "resend_count" not in challenge_columns:
                connection.execute(text(
                    "ALTER TABLE signup_verifications ADD COLUMN resend_count INTEGER NOT NULL DEFAULT 0"
                ))
            connection.execute(text(
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_signup_verifications_email ON signup_verifications (email)"
            ))
            connection.execute(text(
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_signup_verifications_username ON signup_verifications (username)"
            ))


def migrate_chat_schema() -> None:
    """Adds Phase 1/2 chat columns and lookup indexes to existing databases."""
    inspector = inspect(engine)
    tables = set(inspector.get_table_names())
    if not tables:
        return

    dialect = engine.dialect.name
    timestamp_type = "TIMESTAMP WITH TIME ZONE" if dialect == "postgresql" else "DATETIME"
    with engine.begin() as connection:
        if "users" in tables:
            columns = {column["name"]: column for column in inspect(connection).get_columns("users")}
            if "hide_presence" not in columns:
                connection.execute(text("ALTER TABLE users ADD COLUMN hide_presence BOOLEAN NOT NULL DEFAULT FALSE"))
            if "last_seen_at" not in columns:
                connection.execute(text(f"ALTER TABLE users ADD COLUMN last_seen_at {timestamp_type} NULL"))
        if "chat_conversations" in tables:
            columns = {column["name"] for column in inspect(connection).get_columns("chat_conversations")}
            for name in ("buyer_id", "seller_id"):
                if name not in columns:
                    connection.execute(text(
                        f"ALTER TABLE chat_conversations ADD COLUMN {name} VARCHAR(36) "
                        "REFERENCES users(id) ON DELETE CASCADE"
                    ))
            if "listings" in tables:
                connection.execute(text("""
                    UPDATE chat_conversations
                    SET seller_id = COALESCE(seller_id, (
                            SELECT listings.seller_id FROM listings WHERE listings.id = chat_conversations.listing_id
                        )),
                        buyer_id = COALESCE(buyer_id, CASE
                            WHEN participant_a_id = (
                                SELECT listings.seller_id FROM listings WHERE listings.id = chat_conversations.listing_id
                            ) THEN participant_b_id
                            ELSE participant_a_id
                        END)
                    WHERE listing_id IS NOT NULL
                """))
            # Product context can change within one user-to-user thread. Legacy rows
            # stay in place because their IDs are part of encrypted message signatures.
            connection.execute(text("DROP INDEX IF EXISTS uq_chat_conversation_listing_pair"))
            connection.execute(text(
                "CREATE INDEX IF NOT EXISTS ix_chat_conversations_participants_updated "
                "ON chat_conversations (participant_a_id, participant_b_id, updated_at)"
            ))

        if "chat_messages" in tables:
            columns = {column["name"] for column in inspect(connection).get_columns("chat_messages")}
            if "attachment_ids" not in columns:
                default = "JSON NOT NULL DEFAULT '[]'" if dialect == "sqlite" else "JSON NOT NULL DEFAULT '[]'::json"
                connection.execute(text(f"ALTER TABLE chat_messages ADD COLUMN attachment_ids {default}"))
            if "delivered_at" not in columns:
                connection.execute(text(f"ALTER TABLE chat_messages ADD COLUMN delivered_at {timestamp_type} NULL"))
            if "read_at" not in columns:
                connection.execute(text(f"ALTER TABLE chat_messages ADD COLUMN read_at {timestamp_type} NULL"))
            if "envelope_sha256" not in columns:
                connection.execute(text("ALTER TABLE chat_messages ADD COLUMN envelope_sha256 VARCHAR(64) NULL"))
            for name in ("payload_expires_at", "payload_purged_at", "payload_expired_at"):
                if name not in columns:
                    connection.execute(text(f"ALTER TABLE chat_messages ADD COLUMN {name} {timestamp_type} NULL"))
            connection.execute(text(
                "CREATE INDEX IF NOT EXISTS ix_chat_messages_sender_created "
                "ON chat_messages (sender_id, created_at)"
            ))
            connection.execute(text(
                "CREATE INDEX IF NOT EXISTS ix_chat_messages_payload_expires_at "
                "ON chat_messages (payload_expires_at)"
            ))

        if "chat_attachments" in tables:
            columns = {column["name"] for column in inspect(connection).get_columns("chat_attachments")}
            for name in ("payload_expires_at", "payload_purged_at", "payload_expired_at"):
                if name not in columns:
                    connection.execute(text(f"ALTER TABLE chat_attachments ADD COLUMN {name} {timestamp_type} NULL"))
            connection.execute(text(
                "CREATE INDEX IF NOT EXISTS ix_chat_attachments_conversation_created "
                "ON chat_attachments (conversation_id, created_at)"
            ))
            connection.execute(text(
                "CREATE INDEX IF NOT EXISTS ix_chat_attachments_recipient "
                "ON chat_attachments (recipient_id)"
            ))
            connection.execute(text(
                "CREATE INDEX IF NOT EXISTS ix_chat_attachments_sender_created "
                "ON chat_attachments (sender_id, created_at)"
            ))
            connection.execute(text(
                "CREATE INDEX IF NOT EXISTS ix_chat_attachments_payload_expires_at "
                "ON chat_attachments (payload_expires_at)"
            ))

        if "chat_reports" in tables:
            columns = {column["name"] for column in inspect(connection).get_columns("chat_reports")}
            if "selected_evidence" not in columns:
                connection.execute(text("ALTER TABLE chat_reports ADD COLUMN selected_evidence JSON NULL"))

        if "push_devices" in tables:
            columns = {column["name"] for column in inspect(connection).get_columns("push_devices")}
            if "show_chat_previews" not in columns:
                default = "BOOLEAN NOT NULL DEFAULT FALSE" if dialect == "postgresql" else "BOOLEAN NOT NULL DEFAULT 0"
                connection.execute(text(f"ALTER TABLE push_devices ADD COLUMN show_chat_previews {default}"))


def migrate_marketplace_schema() -> None:
    """Adds reservation inventory columns to existing listings without rebuilding user data."""
    inspector = inspect(engine)
    tables = set(inspector.get_table_names())
    if not tables:
        return
    numeric_type = "NUMERIC(18,3)"
    with engine.begin() as connection:
        if "chat_marketplace_offers" in tables:
            connection.execute(text("DROP INDEX IF EXISTS uq_chat_marketplace_one_pending_offer"))
            connection.execute(text(
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_chat_pending_offer_product "
                "ON chat_marketplace_offers (conversation_id, listing_id) WHERE status = 'PENDING'"
            ))
        if "product_reservations" in tables:
            connection.execute(text("DROP INDEX IF EXISTS uq_product_reservations_one_active_conversation"))
            connection.execute(text(
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_chat_active_reservation_product "
                "ON product_reservations (conversation_id, listing_id) WHERE status = 'ACTIVE'"
            ))
        if "listings" in tables:
            columns = {column["name"] for column in inspect(connection).get_columns("listings")}
            definitions = {
                "price_minor_units": "BIGINT NULL",
                "currency_code": "VARCHAR(3) NOT NULL DEFAULT 'INR'",
                "currency_exponent": "INTEGER NOT NULL DEFAULT 2",
                "inventory_quantity": f"{numeric_type} NOT NULL DEFAULT 1.000",
                "reserved_quantity": f"{numeric_type} NOT NULL DEFAULT 0.000",
                "quantity_unit": "VARCHAR(16) NOT NULL DEFAULT 'piece'",
                "inventory_version": "INTEGER NOT NULL DEFAULT 0",
            }
            for name, definition in definitions.items():
                if name not in columns:
                    connection.execute(text(f"ALTER TABLE listings ADD COLUMN {name} {definition}"))
            # Phase 1 listings had only a major-unit float price and no quantity. Preserve the
            # value as integer minor units and treat each historical listing as one piece.
            connection.execute(text(
                "UPDATE listings SET price_minor_units = CAST(ROUND(price * 100) AS BIGINT) "
                "WHERE price_minor_units IS NULL"
            ))
        if "chat_conversations" in tables:
            columns = {column["name"] for column in inspect(connection).get_columns("chat_conversations")}
            if "marketplace_version" not in columns:
                connection.execute(text(
                    "ALTER TABLE chat_conversations ADD COLUMN marketplace_version INTEGER NOT NULL DEFAULT 0"
                ))


def migrate_pickup_schema() -> None:
    """Creates the Phase 3B tables additively; no existing marketplace rows are rewritten."""
    names = (
        "pickup_appointments",
        "reservation_extension_requests",
        "shared_pickup_locations",
        "pickup_reminders",
    )
    tables = [Base.metadata.tables[name] for name in names if name in Base.metadata.tables]
    if tables:
        Base.metadata.create_all(bind=engine, tables=tables, checkfirst=True)


def get_db():
    """Yields a database session and closes it after request handling."""
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()


def migrate_transaction_schema() -> None:
    """Preserve rows and foreign keys while extending SQLite's reservation CHECK."""
    if engine.dialect.name == "sqlite":
        raw = engine.raw_connection()
        try:
            raw.execute("PRAGMA foreign_keys=OFF")
            raw.execute("BEGIN IMMEDIATE")
            row = raw.execute("SELECT sql FROM sqlite_master WHERE type='table' AND name='product_reservations'").fetchone()
            if row and "FULFILLED" not in row[0]:
                indexes = raw.execute("SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name='product_reservations' AND sql IS NOT NULL").fetchall()
                ddl = re.sub(r'^(CREATE TABLE\s+)(?:"product_reservations"|product_reservations)(?=\s*\()',
                             r'\1product_reservations_phase3c', row[0], count=1, flags=re.IGNORECASE)
                ddl = ddl.replace("'ACTIVE','CANCELLED','EXPIRED'", "'ACTIVE','FULFILLED','CANCELLED','EXPIRED'")
                if "product_reservations_phase3c" not in ddl or "FULFILLED" not in ddl:
                    raise RuntimeError("Unrecognized legacy reservation schema; migration rolled back")
                raw.execute(ddl)
                raw.execute("INSERT INTO product_reservations_phase3c SELECT * FROM product_reservations")
                raw.execute("DROP TABLE product_reservations")
                raw.execute("ALTER TABLE product_reservations_phase3c RENAME TO product_reservations")
                for index in indexes:
                    raw.execute(index[0])
            columns = {row[1] for row in raw.execute("PRAGMA table_info(listings)")}
            if "sold_quantity" not in columns:
                raw.execute("ALTER TABLE listings ADD COLUMN sold_quantity NUMERIC(18,3) NOT NULL DEFAULT 0")
            if raw.execute("PRAGMA foreign_key_check").fetchone():
                raise RuntimeError("Transaction migration foreign key validation failed")
            raw.commit()
        except Exception:
            raw.rollback()
            raise
        finally:
            raw.execute("PRAGMA foreign_keys=ON")
            raw.close()
    else:
        with engine.begin() as connection:
            connection.execute(text("ALTER TABLE listings ADD COLUMN IF NOT EXISTS sold_quantity NUMERIC(18,3) NOT NULL DEFAULT 0"))
            connection.execute(text("ALTER TABLE product_reservations DROP CONSTRAINT IF EXISTS ck_product_reservation_status"))
            connection.execute(text("ALTER TABLE product_reservations ADD CONSTRAINT ck_product_reservation_status CHECK (status IN ('ACTIVE','FULFILLED','CANCELLED','EXPIRED'))"))
    with engine.begin() as connection:
        connection.execute(text("CREATE INDEX IF NOT EXISTS ix_reservations_buyer_created ON product_reservations (buyer_id, created_at)"))
        connection.execute(text("CREATE INDEX IF NOT EXISTS ix_reservations_seller_created ON product_reservations (seller_id, created_at)"))
    from app.transactions import ensure_transaction
    from app.models import ProductReservation
    from sqlalchemy import select
    with SessionLocal() as db:
        for reservation in db.scalars(select(ProductReservation)).all():
            ensure_transaction(db, reservation)
        db.commit()
