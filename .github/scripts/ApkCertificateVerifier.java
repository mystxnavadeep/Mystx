import com.android.apksig.ApkVerifier;

import java.io.File;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Verifies an APK with the installed Android build-tools library and emits its
 * verified signer-certificate identities without parsing apksigner's UI output.
 *
 * No platform-range overrides, source-stamp-only verification, signing keys, or
 * certificate/public-key dumps are used. Compile and run with apksigner.jar.
 */
public final class ApkCertificateVerifier {
    private ApkCertificateVerifier() {}

    public static void main(String[] args) {
        if (args.length != 1 || args[0].isBlank()) {
            fail("Expected exactly one readable APK path.", 2);
            return;
        }

        File apk = new File(args[0]);
        if (!apk.isFile() || !apk.canRead()) {
            fail("APK is not a readable regular file.", 2);
            return;
        }

        try {
            ApkVerifier.Result result = new ApkVerifier.Builder(apk).build().verify();
            if (!result.isVerified()
                    || result.containsErrors()
                    || !result.getErrors().isEmpty()
                    || !result.getAllErrors().isEmpty()) {
                fail("APK signature verification failed.", 1);
                return;
            }

            List<X509Certificate> certificates = result.getSignerCertificates();
            if (certificates == null || certificates.isEmpty()) {
                fail("Verified APK has no signer certificates.", 1);
                return;
            }
            certificates = new ArrayList<>(certificates);
            // The canonical list can omit legacy SDK-range identities after rotation.
            // Keep every verified v3/v3.1 signer in the comparison, as well as the
            // canonical signers, without depending on version-specific CLI headers.
            if (result.isVerifiedUsingV3Scheme()) {
                for (ApkVerifier.Result.V3SchemeSignerInfo signer : result.getV3SchemeSigners()) {
                    certificates.add(signer.getCertificate());
                }
            }
            if (result.isVerifiedUsingV31Scheme()) {
                for (ApkVerifier.Result.V3SchemeSignerInfo signer : result.getV31SchemeSigners()) {
                    certificates.add(signer.getCertificate());
                }
            }

            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            TreeSet<String> identities = new TreeSet<>();
            for (X509Certificate certificate : certificates) {
                if (certificate == null) {
                    fail("Verified APK contains an invalid signer certificate.", 1);
                    return;
                }
                byte[] digest = sha256.digest(certificate.getEncoded());
                StringBuilder hex = new StringBuilder(64);
                for (byte value : digest) {
                    int unsigned = value & 0xff;
                    hex.append(Character.forDigit(unsigned >>> 4, 16));
                    hex.append(Character.forDigit(unsigned & 0x0f, 16));
                }
                if (hex.length() != 64) {
                    fail("Unexpected signer-certificate digest length.", 1);
                    return;
                }
                identities.add(hex.toString());
            }

            // Emit nothing until every verification and certificate conversion succeeds.
            for (String identity : identities) {
                System.out.println("MYSTX_SIGNER_SHA256=" + identity);
            }
        } catch (Exception error) {
            // Exception text can contain APK-controlled metadata. Keep failure output fixed.
            fail("APK verification or certificate encoding could not be completed.", 1);
        }
    }

    private static void fail(String message, int code) {
        System.err.println(message);
        System.exit(code);
    }
}
