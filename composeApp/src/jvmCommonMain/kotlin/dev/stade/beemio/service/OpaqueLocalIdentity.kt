package dev.stade.beemio.service

import dev.stade.beemio.core.Identity
import dev.stade.beemio.core.OpaqueIdentitySigner
import dev.stade.beemio.core.PublicIdentity
import dev.stade.beemio.crypto.ensureCoreNative
import dev.stade.core.BeemioOpaqueIdentity

internal object OpaqueLocalIdentity {
    fun generate(): Identity {
        ensureCoreNative()
        return BeemioOpaqueIdentity.generate().asProduct()
    }

    fun migrate(record: ByteArray): Identity {
        ensureCoreNative()
        return BeemioOpaqueIdentity.importAuthenticatedLegacy(record).asProduct()
    }

    fun open(record: ByteArray, key: ByteArray): Identity {
        ensureCoreNative()
        return BeemioOpaqueIdentity.open(record, key).asProduct()
    }

    private fun BeemioOpaqueIdentity.asProduct(): Identity {
        try {
            return Identity(PublicIdentity.decode(publicIdentity()), object : OpaqueIdentitySigner {
                override fun sign(message: ByteArray): ByteArray = signV1(message)
                override fun seal(key: ByteArray): ByteArray = this@asProduct.seal(key)
                override fun close() = destroy()
            })
        } catch (failure: Throwable) {
            destroy()
            throw failure
        }
    }
}
