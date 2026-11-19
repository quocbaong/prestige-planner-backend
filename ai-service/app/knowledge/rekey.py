"""Rotate private knowledge ciphertext in resumable transactions."""

from psycopg import sql

from app.config import Settings
from app.knowledge.crypto import KnowledgeCipher
from app.persistence.db import create_pool, transaction


def rekey(pool, cipher, batch_size=100):
    if not cipher.available or batch_size < 1:
        raise ValueError("Knowledge encryption unavailable or invalid batch size")
    current_id = cipher.encrypt("", "key-id", 1, "doc")[1:9]
    counts = {"versions": 0, "chunks": 0}
    for table, ciphertext, key_id, index, label in (
        ("knowledge_document_versions", "text_ciphertext", "text_key_id", None, "versions"),
        ("knowledge_chunks", "content_ciphertext", "content_key_id", "chunk_index", "chunks"),
    ):
        index_expr = sql.Identifier(index) if index else sql.SQL("'doc'")
        while True:
            with transaction(pool) as conn:
                query = sql.SQL(
                    "SELECT document_id, document_version, {}, {} FROM {} "
                    "WHERE scope=%s AND {} <> %s ORDER BY document_id, "
                    "document_version, {} LIMIT %s FOR UPDATE"
                ).format(
                    index_expr,
                    sql.Identifier(ciphertext),
                    sql.Identifier(table),
                    sql.Identifier(key_id),
                    sql.Identifier(index) if index else sql.Identifier("document_id"),
                )
                rows = conn.execute(query, ("EVENT_OWNER_ONLY", current_id, batch_size)).fetchall()
                for doc, version, chunk, blob in rows:
                    plain = cipher.decrypt(bytes(blob), doc, version, chunk)
                    encrypted = cipher.encrypt(plain, doc, version, chunk)
                    condition = sql.SQL(" AND chunk_index=%s") if index else sql.SQL("")
                    update = (
                        sql.SQL(
                            "UPDATE {} SET {}=%s, {}=%s WHERE document_id=%s "
                            "AND document_version=%s"
                        ).format(
                            sql.Identifier(table),
                            sql.Identifier(ciphertext),
                            sql.Identifier(key_id),
                        )
                        + condition
                    )
                    params = (encrypted, current_id, doc, version)
                    conn.execute(update, (*params, chunk) if index else params)
                counts[label] += len(rows)
            if not rows:
                break
    return counts


def main():
    settings = Settings.from_environment()
    cipher = KnowledgeCipher(
        settings.ai_knowledge_encryption_key.reveal(),
        settings.ai_knowledge_encryption_previous_keys.reveal(),
    )
    pool = create_pool(settings)
    pool.open(wait=True)
    try:
        counts = rekey(pool, cipher)
        print(f"versions={counts['versions']} chunks={counts['chunks']}")
    finally:
        pool.close()


if __name__ == "__main__":
    main()
