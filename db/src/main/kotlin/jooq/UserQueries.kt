package com.moshy.drugcalc.db.jooq

import com.moshy.drugcalc.db.generated.tables.references.USERS
import com.moshy.drugcalc.types.login.StoredUser
import com.moshy.drugcalc.types.login.User
import org.jooq.impl.DSL

internal suspend fun AsyncJooq.getUser(name: String): User? =
    dsl {
        select(USERS.NAME, USERS.IS_ADMIN)
            .from(USERS)
            .where(USERS.NAME.eq(name))
    }.suspendedBlockingFetch {
        fetchOne()?.let { record ->
            User(
                name = requireNotNull(record.get(USERS.NAME)) { "null user name" },
                isAdmin = requireNotNull(record.get(USERS.IS_ADMIN)) { "null user admin flag" },
            )
        }
    }

internal suspend fun AsyncJooq.getUserCredentials(name: String): StoredUser? =
    dsl {
        select(USERS.NAME, USERS.PASSWORD_HASH, USERS.IS_ADMIN)
            .from(USERS)
            .where(USERS.NAME.eq(name))
    }.suspendedBlockingFetch {
        fetchOne()?.let { record ->
            StoredUser(
                name = requireNotNull(record.get(USERS.NAME)) { "null user name" },
                passwordHash = requireNotNull(record.get(USERS.PASSWORD_HASH)) { "null password hash" },
                isAdmin = requireNotNull(record.get(USERS.IS_ADMIN)) { "null user admin flag" },
            )
        }
    }

internal suspend fun AsyncJooq.putUser(user: StoredUser): Boolean =
    suspendedBlockingTransaction { ctx ->
        ctx.insertInto(USERS, USERS.NAME, USERS.PASSWORD_HASH, USERS.IS_ADMIN)
            .values(user.name, user.passwordHash, user.isAdmin)
            .onConflict(USERS.NAME)
            .doUpdate()
            .set(USERS.PASSWORD_HASH, user.passwordHash)
            .set(USERS.IS_ADMIN, user.isAdmin)
            .set(USERS.UPDATED, DSL.currentLocalDateTime())
            .execute() > 0
    }
