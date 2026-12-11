//
//  org_cryptomator_macos_keychain_MacKeychain_Native.m
//  Integrations
//
//  Created by Sebastian Stenzel on 29.08.16.
//  Copyright © 2016 Cryptomator. All rights reserved.
//

#import "org_cryptomator_macos_keychain_MacKeychain_Native.h"
#import <Foundation/Foundation.h>
#import <Security/Security.h>
#import <LocalAuthentication/LocalAuthentication.h>

static LAContext *sharedContext = nil;
static LAContext* getSharedLAContext(void) {
	static dispatch_once_t onceToken;
	dispatch_once(&onceToken, ^{
		sharedContext = [[LAContext alloc] init];
	});
	return sharedContext;
}

// returns nil without further JNI calls, if a previous call left an exception pending
static NSString* stringFromByteArray(JNIEnv *env, jbyteArray array) {
	if ((*env)->ExceptionCheck(env)) {
		return nil;
	}
	jbyte *bytes = (*env)->GetByteArrayElements(env, array, NULL);
	if (bytes == NULL) {
		return nil;
	}
	NSString *string = [[NSString alloc] initWithBytes:bytes length:(*env)->GetArrayLength(env, array) encoding:NSUTF8StringEncoding];
	(*env)->ReleaseByteArrayElements(env, array, bytes, JNI_ABORT);
	return string;
}

// Items requiring user presence live in the data protection keychain, all others in the file-based keychain. Storing and loading target one of them explicitly,
// because a query spanning both reports a failed authentication in the data protection keychain as errSecItemNotFound.
static NSDictionary* itemQuery(NSString *service, NSString *account, BOOL dataProtectionKeychain) {
	return @{
		(__bridge id)kSecClass: (__bridge id)kSecClassGenericPassword,
		(__bridge id)kSecAttrService: service,
		(__bridge id)kSecAttrAccount: account,
		(__bridge id)kSecUseDataProtectionKeychain: @(dataProtectionKeychain)
	};
}

// Query for an item in the user's default keychain, which is where SecItemAdd stores new items. Without a search list, a query spans all file-based keychains in the user's search list
// and fails with a cancelled unlock prompt, if a matching item resides in a locked one. Returns nil and sets the status, if there is no default keychain.
static NSMutableDictionary* defaultKeychainQuery(NSString *service, NSString *account, OSStatus *status) {
	SecKeychainRef keychain = NULL;
	// deprecated along with all of SecKeychain, but there is no other way to address a specific file-based keychain:
	#pragma clang diagnostic push
	#pragma clang diagnostic ignored "-Wdeprecated-declarations"
	*status = SecKeychainCopyDefault(&keychain);
	#pragma clang diagnostic pop
	if (*status != errSecSuccess || keychain == NULL) {
		return nil;
	}
	NSMutableDictionary *query = [itemQuery(service, account, NO) mutableCopy];
	query[(__bridge id)kSecMatchSearchList] = @[(__bridge_transfer id)keychain];
	return query;
}

// without an entitlement granting a keychain access group, the data protection keychain is unavailable, so depending on the operation, it reports either status:
static BOOL isAbsentFromDataProtectionKeychain(OSStatus status) {
	return status == errSecItemNotFound || status == errSecMissingEntitlement;
}

JNIEXPORT jint JNICALL Java_org_cryptomator_macos_keychain_MacKeychain_00024Native_storePassword(JNIEnv *env, jobject thisObj, jbyteArray service, jbyteArray key, jbyteArray password, jboolean requireOsAuthentication) {
	NSString *serviceString = stringFromByteArray(env, service);
	NSString *keyString = stringFromByteArray(env, key);
	jbyte *pwStr = (*env)->ExceptionCheck(env) ? NULL : (*env)->GetByteArrayElements(env, password, NULL);

	OSStatus status = errSecParam;

	if (serviceString && keyString && pwStr) {
		NSData *passwordData = [NSData dataWithBytes:pwStr length:(*env)->GetArrayLength(env, password)];
		BOOL protectedItemStored = NO;
		if (requireOsAuthentication) {
			id accessControl = (__bridge_transfer id)SecAccessControlCreateWithFlags(kCFAllocatorDefault, kSecAttrAccessibleWhenUnlocked, kSecAccessControlUserPresence, NULL);
			if (accessControl) {
				NSDictionary *protectedQuery = itemQuery(serviceString, keyString, YES);
				status = SecItemDelete((__bridge CFDictionaryRef)protectedQuery);
				if (status == errSecSuccess || status == errSecItemNotFound) {
					NSMutableDictionary *attributes = [protectedQuery mutableCopy];
					attributes[(__bridge id)kSecValueData] = passwordData;
					attributes[(__bridge id)kSecAttrAccessControl] = accessControl;
					status = SecItemAdd((__bridge CFDictionaryRef)attributes, NULL);
				}
				protectedItemStored = status == errSecSuccess;
			}
		} else {
			// an existing protected item takes precedence when loading, so update it in place. The update keeps its protection and requires the user to authenticate:
			NSDictionary *valueAttributes = @{(__bridge id)kSecValueData: passwordData};
			NSMutableDictionary *protectedQuery = [itemQuery(serviceString, keyString, YES) mutableCopy];
			protectedQuery[(__bridge id)kSecUseAuthenticationContext] = getSharedLAContext();
			status = SecItemUpdate((__bridge CFDictionaryRef)protectedQuery, (__bridge CFDictionaryRef)valueAttributes);
			protectedItemStored = status == errSecSuccess;
			if (isAbsentFromDataProtectionKeychain(status)) {
				NSDictionary *query = defaultKeychainQuery(serviceString, keyString, &status);
				if (query) {
					status = SecItemUpdate((__bridge CFDictionaryRef)query, (__bridge CFDictionaryRef)valueAttributes);
				}
				if (status == errSecItemNotFound) {
					NSMutableDictionary *attributes = [itemQuery(serviceString, keyString, NO) mutableCopy];
					attributes[(__bridge id)kSecValueData] = passwordData;
					status = SecItemAdd((__bridge CFDictionaryRef)attributes, NULL);
				}
			}
		}
		if (protectedItemStored) {
			// delete the unprotected item only once the protected one is stored, so that a failed store never loses the password:
			OSStatus deleteStatus = errSecSuccess;
			NSDictionary *query = defaultKeychainQuery(serviceString, keyString, &deleteStatus);
			if (query) {
				deleteStatus = SecItemDelete((__bridge CFDictionaryRef)query);
			}
			if (deleteStatus != errSecItemNotFound) {
				status = deleteStatus;
			}
		}
		if (status != errSecSuccess) {
			NSLog(@"Error storing item in keychain. Status code: %d", (int)status);
		}
	} else {
		NSLog(@"Invalid input: service or key string conversion failed or password unavailable");
	}

	if (pwStr) {
		(*env)->ReleaseByteArrayElements(env, password, pwStr, JNI_ABORT);
	}
	return status;
}

JNIEXPORT jobject JNICALL Java_org_cryptomator_macos_keychain_MacKeychain_00024Native_loadPassword(JNIEnv *env, jobject thisObj, jbyteArray service, jbyteArray key) {
	NSString *serviceString = stringFromByteArray(env, service);
	NSString *keyString = stringFromByteArray(env, key);

	OSStatus status = errSecParam;
	NSData *passwordData = nil;
	jboolean dataProtectionKeychain = JNI_FALSE;

	if (serviceString && keyString) { // guard both NSStrings not to be NIL
		// find existing, preferring the protected item:
		NSMutableDictionary *query = [itemQuery(serviceString, keyString, YES) mutableCopy];
		query[(__bridge id)kSecReturnData] = @YES;
		query[(__bridge id)kSecMatchLimit] = (__bridge id)kSecMatchLimitOne;
		query[(__bridge id)kSecUseAuthenticationContext] = getSharedLAContext();
		CFTypeRef result = NULL;
		status = SecItemCopyMatching((__bridge CFDictionaryRef)query, &result);
		if (status == errSecSuccess) {
			dataProtectionKeychain = JNI_TRUE;
		} else if (isAbsentFromDataProtectionKeychain(status)) {
			NSMutableDictionary *unprotectedQuery = defaultKeychainQuery(serviceString, keyString, &status);
			if (unprotectedQuery) {
				unprotectedQuery[(__bridge id)kSecReturnData] = @YES;
				unprotectedQuery[(__bridge id)kSecMatchLimit] = (__bridge id)kSecMatchLimitOne;
				status = SecItemCopyMatching((__bridge CFDictionaryRef)unprotectedQuery, &result);
			}
		}
		if (status == errSecSuccess && result != NULL) {
			passwordData = (__bridge_transfer NSData *)result;
		} else if (status != errSecItemNotFound) {
			NSLog(@"Error retrieving item from keychain. Status code: %d", (int)status);
		}
	} else {
		NSLog(@"Invalid input: service or key string conversion failed");
	}

	if ((*env)->ExceptionCheck(env)) {
		return NULL;
	}
	jbyteArray password = NULL;
	if (passwordData) {
		password = (*env)->NewByteArray(env, (int)passwordData.length);
		if (password == NULL) {
			return NULL;
		}
		(*env)->SetByteArrayRegion(env, password, 0, (int)passwordData.length, (jbyte *)passwordData.bytes);
	}
	jclass resultClass = (*env)->FindClass(env, "org/cryptomator/macos/keychain/MacKeychain$LoadResult");
	if (resultClass == NULL) {
		return NULL;
	}
	jmethodID resultConstructor = (*env)->GetMethodID(env, resultClass, "<init>", "(I[BZ)V");
	if (resultConstructor == NULL) {
		return NULL;
	}
	return (*env)->NewObject(env, resultClass, resultConstructor, (jint)status, password, dataProtectionKeychain);
}

JNIEXPORT jint JNICALL Java_org_cryptomator_macos_keychain_MacKeychain_00024Native_deletePassword(JNIEnv *env, jobject thisObj, jbyteArray service, jbyteArray key) {
	NSString *serviceString = stringFromByteArray(env, service);
	NSString *keyString = stringFromByteArray(env, key);

	OSStatus status = errSecParam;

	if (serviceString && keyString) { // guard both NSStrings not to be NIL
		// removes protected and unprotected items alike:
		NSMutableDictionary *protectedQuery = [itemQuery(serviceString, keyString, YES) mutableCopy];
		protectedQuery[(__bridge id)kSecUseAuthenticationContext] = getSharedLAContext();
		OSStatus protectedStatus = SecItemDelete((__bridge CFDictionaryRef)protectedQuery);
		NSDictionary *query = defaultKeychainQuery(serviceString, keyString, &status);
		if (query) {
			status = SecItemDelete((__bridge CFDictionaryRef)query);
		}
		// a failure to delete the protected item takes precedence, and so does its deletion over a missing unprotected item:
		if (!isAbsentFromDataProtectionKeychain(protectedStatus) && (protectedStatus != errSecSuccess || status == errSecItemNotFound)) {
			status = protectedStatus;
		}
		if (status != errSecSuccess) {
			NSLog(@"Error deleting item from keychain. Status code: %d", (int)status);
		}
	} else {
		NSLog(@"Invalid input: service or key string conversion failed");
	}

	return status;
}

JNIEXPORT jboolean JNICALL Java_org_cryptomator_macos_keychain_MacKeychain_00024Native_isOsAuthenticationAvailable(JNIEnv *env, jobject thisObj) {
	NSError *error = nil;
	LAContext *context = getSharedLAContext();
	// matches kSecAccessControlUserPresence, which falls back to the user's password when biometrics are unavailable:
	if (![context canEvaluatePolicy:LAPolicyDeviceOwnerAuthentication error:&error]) {
		NSLog(@"Device owner authentication is not available: %@", error.localizedDescription);
		return JNI_FALSE;
	}
	// Protected items require the data protection keychain, which is only accessible with an entitlement granting a keychain access group.
	// Without it, lookups merely find nothing, while deleting a never-existing item reports the missing entitlement:
	NSDictionary *probe = @{
		(__bridge id)kSecClass: (__bridge id)kSecClassGenericPassword,
		(__bridge id)kSecAttrService: [NSUUID UUID].UUIDString,
		(__bridge id)kSecUseDataProtectionKeychain: @YES
	};
	if (SecItemDelete((__bridge CFDictionaryRef)probe) == errSecMissingEntitlement) {
		NSLog(@"Data protection keychain is not available: missing entitlement");
		return JNI_FALSE;
	}
	return JNI_TRUE;
}
