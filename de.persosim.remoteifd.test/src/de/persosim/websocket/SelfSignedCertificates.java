package de.persosim.websocket;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Date;
import java.util.concurrent.atomic.AtomicLong;

import org.bouncycastle.asn1.ASN1EncodableVector;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.DERBitString;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x509.TBSCertificate;
import org.bouncycastle.asn1.x509.Time;
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator;

/**
 * RSA key pairs with self-signed certificates for the tests, built from the ASN.1 classes alone and signed by
 * the JDK. The certificate builders of {@code bcpkix} cannot be used here: a test run puts {@code bcprov-jdk18on}
 * in front of the {@code bcpkix-lts8on} the product bundles, and its operator classes then fail to initialise.
 */
public final class SelfSignedCertificates {

	private static final AtomicLong SERIAL = new AtomicLong(System.currentTimeMillis());
	private static final long DAY_MS = 24L * 60 * 60 * 1000;

	private SelfSignedCertificates() {
	}

	public static KeyPair rsaKeyPair() throws GeneralSecurityException {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(2048);
		return generator.generateKeyPair();
	}

	public static Certificate selfSigned(KeyPair keys, String commonName) throws GeneralSecurityException {
		try {
			AlgorithmIdentifier sha256WithRsa = new AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption,
					DERNull.INSTANCE);
			X500Name name = new X500Name("CN=" + commonName);
			long now = System.currentTimeMillis();

			V3TBSCertificateGenerator tbs = new V3TBSCertificateGenerator();
			tbs.setSerialNumber(new ASN1Integer(BigInteger.valueOf(SERIAL.incrementAndGet())));
			tbs.setSignature(sha256WithRsa);
			tbs.setIssuer(name);
			tbs.setSubject(name);
			tbs.setStartDate(new Time(new Date(now - DAY_MS)));
			tbs.setEndDate(new Time(new Date(now + DAY_MS)));
			tbs.setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded()));
			TBSCertificate tbsCertificate = tbs.generateTBSCertificate();

			Signature signer = Signature.getInstance("SHA256withRSA");
			signer.initSign(keys.getPrivate());
			signer.update(tbsCertificate.getEncoded(ASN1Encoding.DER));

			ASN1EncodableVector certificate = new ASN1EncodableVector();
			certificate.add(tbsCertificate);
			certificate.add(sha256WithRsa);
			certificate.add(new DERBitString(signer.sign()));
			byte[] encoded = new DERSequence(certificate).getEncoded(ASN1Encoding.DER);
			return CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(encoded));
		} catch (java.io.IOException e) {
			throw new GeneralSecurityException("Certificate could not be encoded", e);
		}
	}
}
