/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package software.amazon.awssdk.s3.mockserver.server.helpers.sigv4a;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;

final class P256 {

    static final ECParameterSpec PARAMS = params();

    static final BigInteger P = new BigInteger(
            "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16);
    static final BigInteger N = PARAMS.getOrder();

    private static final BigInteger A = PARAMS.getCurve().getA();
    private static final ECPoint G = PARAMS.getGenerator();
    private static final BigInteger TWO = BigInteger.valueOf(2);
    private static final BigInteger THREE = BigInteger.valueOf(3);

    private P256() {
    }

    static ECPublicKey publicKey(BigInteger d) {
        if (d.signum() <= 0 || d.compareTo(N) >= 0) {
            throw new IllegalArgumentException("a P-256 private key is in [1, n-1]");
        }
        try {
            return (ECPublicKey) KeyFactory.getInstance("EC")
                    .generatePublic(new ECPublicKeySpec(multiply(G, d), PARAMS));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the JDK refused a P-256 public key", e);
        }
    }

    static ECPoint multiply(ECPoint point, BigInteger k) {
        ECPoint result = ECPoint.POINT_INFINITY;
        for (int i = k.bitLength() - 1; i >= 0; i--) {
            result = add(result, result);
            if (k.testBit(i)) {
                result = add(result, point);
            }
        }
        return result;
    }

    static ECPoint add(ECPoint p, ECPoint q) {
        if (p.equals(ECPoint.POINT_INFINITY)) {
            return q;
        }
        if (q.equals(ECPoint.POINT_INFINITY)) {
            return p;
        }
        BigInteger px = p.getAffineX();
        BigInteger py = p.getAffineY();
        BigInteger qx = q.getAffineX();
        BigInteger qy = q.getAffineY();
        BigInteger lambda;
        if (px.equals(qx)) {
            if (!py.equals(qy) || py.signum() == 0) {
                return ECPoint.POINT_INFINITY;
            }
            lambda = THREE.multiply(px).multiply(px).add(A).multiply(TWO.multiply(py).modInverse(P)).mod(P);
        } else {
            lambda = qy.subtract(py).multiply(qx.subtract(px).modInverse(P)).mod(P);
        }
        BigInteger x = lambda.multiply(lambda).subtract(px).subtract(qx).mod(P);
        BigInteger y = lambda.multiply(px.subtract(x)).subtract(py).mod(P);
        return new ECPoint(x, y);
    }

    private static ECParameterSpec params() {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            return parameters.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the JDK does not offer the P-256 curve", e);
        }
    }
}
