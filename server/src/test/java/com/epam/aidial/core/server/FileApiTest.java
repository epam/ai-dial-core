package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.AutoSharedData;
import com.epam.aidial.core.server.data.Bucket;
import com.epam.aidial.core.server.vertx.stream.BlobWriteStream;
import com.epam.aidial.core.storage.blobstore.BlobStorage;
import com.epam.aidial.core.storage.data.MetadataBase;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.codec.BodyCodec;
import io.vertx.ext.web.multipart.MultipartForm;
import io.vertx.junit5.Checkpoint;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.HttpHeaders;
import org.jclouds.ContextBuilder;
import org.jclouds.blobstore.BlobStore;
import org.jclouds.blobstore.BlobStoreContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.File;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.Assert.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@ExtendWith(VertxExtension.class)
@Slf4j
public class FileApiTest extends ResourceBaseTest {

    private static final String TEST_FILE_CONTENT = "Test file content";
    private static final String TEST_FILE_ETAG = "\"ac79653edeb65ab5563585f2d5f14fe9\"";

    private BlobStorage fixtureStorage;
    private BlobStore originalBackend;
    private BlobStoreContext transientBackendContext;

    @BeforeEach
    void installPortableBlobBackend() throws Exception {
        if (File.separatorChar != '\\') {
            return;
        }
        // Real multipart staging timestamps contain colons, which Windows filenames cannot represent.
        fixtureStorage = dial.getProxy().getStorage();
        originalBackend = (BlobStore) resolveBlobBackendField().get(fixtureStorage);
        transientBackendContext = ContextBuilder.newBuilder("transient").buildView(BlobStoreContext.class);
        transientBackendContext.getBlobStore().createContainerInLocation(null, "test");
        resolveBlobBackendField().set(fixtureStorage, transientBackendContext.getBlobStore());
    }

    @Override
    @AfterEach
    void destroy() throws Exception {
        try {
            // Stop Core before closing the transient provider, so scheduled storage work cannot outlive it.
            super.destroy();
        } finally {
            if (transientBackendContext != null) {
                try {
                    resolveBlobBackendField().set(fixtureStorage, originalBackend);
                } finally {
                    transientBackendContext.close();
                }
            }
        }
    }

    private static Field resolveBlobBackendField() throws NoSuchFieldException {
        Field field = BlobStorage.class.getDeclaredField("blobStore");
        field.setAccessible(true);
        return field;
    }

    @Test
    public void testBucket(Vertx vertx, VertxTestContext context) {
        WebClient client = WebClient.create(vertx);
        client.get(serverPort, "localhost", "/v1/bucket")
                .putHeader("Api-key", "proxyKey2")
                .as(BodyCodec.json(Bucket.class))
                .send(context.succeeding(response -> {
                    context.verify(() -> {
                        assertEquals(200, response.statusCode());
                        assertEquals(new Bucket("7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt", null), response.body());
                        context.completeNow();
                    });
                }));
    }

    @Test
    public void testPerRequestBucket(Vertx vertx, VertxTestContext context) {
        // creating per-request API key with proxyKey1 as originator
        // and proxyKey2 caller
        ApiKeyData projectApiKeyData = apiKeyStore.getApiKeyData("proxyKey1", null).result();
        ApiKeyData apiKeyData2 = new ApiKeyData();
        apiKeyData2.setOriginalKey(projectApiKeyData.getOriginalKey());

        // set deployment ID for proxyKey2
        apiKeyData2.setSourceDeployment("EPM-RTC-RAIL");
        apiKeyStore.assignPerRequestApiKey(apiKeyData2);

        String apiKey2 = apiKeyData2.getPerRequestKey();

        Checkpoint checkpoint = context.checkpoint(3);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify proxyKey1 bucket
            client.get(serverPort, "localhost", "/v1/bucket")
                    .putHeader("Api-key", "proxyKey1")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            assertEquals("{\"bucket\":\"3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST\"}", response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));
            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify proxyKey2 bucket
            client.get(serverPort, "localhost", "/v1/bucket")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            assertEquals("{\"bucket\":\"7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt\"}", response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));
            return promise.future();
        }).andThen((result) -> {
            // verify per-request key bucket and app-data
            client.get(serverPort, "localhost", "/v1/bucket")
                    .putHeader("Api-key", apiKey2)
                    .as(BodyCodec.json(Bucket.class))
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            assertEquals(new Bucket("7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                    "3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL"), response.body());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testEmptyFilesList(Vertx vertx, VertxTestContext context) {
        WebClient client = WebClient.create(vertx);

        client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                .putHeader("Api-key", "proxyKey2")
                .as(BodyCodec.string())
                .send(context.succeeding(response -> {
                    context.verify(() -> {
                        assertEquals(200, response.statusCode());
                        assertEquals("application/json", response.getHeader(HttpHeaders.CONTENT_TYPE));
                        verifyJsonNotExact("""
                                    {
                                      "name":null,
                                      "parentPath":null,
                                      "bucket":"7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url":"files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType":"FOLDER",
                                      "resourceType":"FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items":[]
                                    }
                                    """, response.body());
                        context.completeNow();
                    });
                }));
    }

    @Test
    public void testMetadataContentType(Vertx vertx, VertxTestContext context) {
        WebClient client = WebClient.create(vertx);

        client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                .putHeader("Api-key", "proxyKey2")
                .putHeader(HttpHeaders.ACCEPT, MetadataBase.MIME_TYPE)
                .as(BodyCodec.string())
                .send(context.succeeding(response -> {
                    context.verify(() -> {
                        assertEquals(200, response.statusCode());
                        assertEquals(MetadataBase.MIME_TYPE, response.getHeader(HttpHeaders.CONTENT_TYPE));
                        verifyJsonNotExact("""
                                    {
                                      "name":null,
                                      "parentPath":null,
                                      "bucket":"7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url":"files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType":"FOLDER",
                                      "resourceType":"FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items":[]
                                    }
                                    """, response.body());
                        context.completeNow();
                    });
                }));
    }

    @Test
    public void testFileNotFound(Vertx vertx, VertxTestContext context) {
        WebClient client = WebClient.create(vertx);
        client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.txt")
                .putHeader("Api-key", "proxyKey2")
                .as(BodyCodec.buffer())
                .send(context.succeeding(response -> {
                    context.verify(() -> {
                        assertEquals(404, response.statusCode());
                        assertNull(response.body());
                        context.completeNow();
                    });
                }));
    }

    @Test
    public void testInvalidFileUploadUrl(Vertx vertx, VertxTestContext context) {
        WebClient client = WebClient.create(vertx);
        client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/")
                .putHeader("Api-key", "proxyKey2")
                .as(BodyCodec.string())
                .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                        context.succeeding(response -> {
                            context.verify(() -> {
                                assertEquals(400, response.statusCode());
                                assertEquals("File name is missing", response.body());
                                context.completeNow();
                            });
                        })
                );
    }

    @Test
    public void testInvalidFileUploadUrl2(Vertx vertx, VertxTestContext context) {
        WebClient client = WebClient.create(vertx);
        client.put(serverPort, "localhost", "/v1/files/testbucket/")
                .putHeader("Api-key", "proxyKey2")
                .as(BodyCodec.string())
                .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                        context.succeeding(response -> {
                            context.verify(() -> {
                                assertEquals(400, response.statusCode());
                                assertEquals("Url has invalid bucket: files/testbucket/", response.body());
                                context.completeNow();
                            });
                        })
                );
    }

    @Test
    public void testDownloadFromAnotherBucket(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(2);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "file.txt",
                                              "parentPath" : null,
                                              "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                              "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-RAIL",
                                              "contentLength" : 17,
                                              "contentType" : "text/custom"
                                            }
                                            """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );
            return promise.future();
        }).andThen((mapper) -> {
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.txt")
                    .putHeader("Api-key", "proxyKey1")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(403, response.statusCode());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testFileUploadIntoAnotherBucket(Vertx vertx, VertxTestContext context) {
        WebClient client = WebClient.create(vertx);
        client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.txt")
                .putHeader("Api-key", "proxyKey1")
                .as(BodyCodec.string())
                .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                        context.succeeding(response -> {
                            context.verify(() -> {
                                assertEquals(403, response.statusCode());
                                context.completeNow();
                            });
                        })
                );
    }

    @Test
    public void testFileUploadWithInvalidPath(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(3);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose(mapper -> {
            Promise<Void> promise = Promise.promise();
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(400, response.statusCode());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );
            return promise.future();
        }).compose(mapper -> {
            Promise<Void> promise = Promise.promise();
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1./file")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(400, response.statusCode());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );
            return promise.future();
        }).andThen(ignore -> {
            // verify file with invalid path can be downloaded
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(404, response.statusCode());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testUploadFileWithWrongContentType(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(2);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify no files
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : null,
                                      "parentPath" : null,
                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items" : [ ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file with wrong content type
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/%D1%84%D0%B0%D0%B9%D0%BB.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader("content-type", "wrong-multipart/form-data")
                    .as(BodyCodec.string())
                    .send(
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(400, response.statusCode());
                                    assertEquals("Request must have a valid content-type header to decode a multipart request", response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        });
    }

    @Test
    public void testFileUpload(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(4);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify no files
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : null,
                                      "parentPath" : null,
                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items" : [ ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/%D1%84%D0%B0%D0%B9%D0%BB.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("файл.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "файл.txt",
                                              "parentPath" : null,
                                              "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                              "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/%D1%84%D0%B0%D0%B9%D0%BB.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-RAIL",
                                              "contentLength" : 17,
                                              "contentType" : "text/custom"
                                            }
                                            """, response.body());
                                    assertEquals(TEST_FILE_ETAG, response.getHeader(HttpHeaders.ETAG));
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // read test file
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/%D1%84%D0%B0%D0%B9%D0%BB.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> context.verify(() -> {
                        assertEquals(200, response.statusCode());
                        assertEquals(TEST_FILE_CONTENT, response.body());
                        assertEquals(TEST_FILE_ETAG, response.getHeader(HttpHeaders.ETAG));
                        checkpoint.flag();
                        promise.complete();
                    })));

            return promise.future();
        }).andThen((result) -> {
            // verify uploaded file can be listed
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : null,
                                      "parentPath" : null,
                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items" : [ {
                                        "name" : "файл.txt",
                                        "parentPath" : null,
                                        "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                        "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/%D1%84%D0%B0%D0%B9%D0%BB.txt",
                                        "nodeType" : "ITEM",
                                        "resourceType" : "FILE",
                                        "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                        "updatedAt" : "@ignore",
                                        "contentLength" : 0,
                                        "contentType" : "text/custom"
                                      } ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testBigFileUpload(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(4);
        WebClient client = WebClient.create(vertx);

        byte[] content = new byte[(int) (BlobWriteStream.MIN_PART_SIZE_BYTES * 1.5)];
        IntStream.range(0, content.length).forEach(i -> content[i] = (byte) i);
        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify no files
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name":null,
                                      "parentPath":null,
                                      "bucket":"7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url":"files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType":"FOLDER",
                                      "resourceType":"FILE",
                                      "items":[]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.bin", content, "application/x-binary"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                               "name" : "file.bin",
                                               "parentPath" : null,
                                               "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                               "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin",
                                               "nodeType" : "ITEM",
                                               "resourceType" : "FILE",
                                               "createdAt" : "@ignore",
                                               "updatedAt" : "@ignore",
                                               "etag" : "@ignore",
                                               "contentLength" : 7864320,
                                               "contentType" : "application/x-binary"
                                             }
                                            """, response.body());
                                    String etag = response.getHeader(HttpHeaders.ETAG);
                                    Assertions.assertNotNull(etag);
                                    Assertions.assertTrue(etag.startsWith("\""));
                                    Assertions.assertTrue(etag.endsWith("\""));

                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // read test file
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.buffer())
                    .send(context.succeeding(response -> context.verify(() -> {
                        assertEquals(200, response.statusCode());
                        assertArrayEquals(content, response.body().getBytes());
                        Assertions.assertNotNull(response.getHeader(HttpHeaders.ETAG));
                        checkpoint.flag();
                        promise.complete();
                    })));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // // verify metadata of uploaded file
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> context.verify(() -> {
                        assertEquals(200, response.statusCode());
                        verifyJsonNotExact("""
                                {
                                   "name" : "file.bin",
                                   "parentPath" : null,
                                   "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                   "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin",
                                   "nodeType" : "ITEM",
                                   "resourceType" : "FILE",
                                   "createdAt" : "@ignore",
                                   "updatedAt" : "@ignore",
                                   "etag" : "@ignore",
                                   "author" : "EPM-RTC-RAIL",
                                   "contentLength" : 7864320,
                                   "contentType" : "application/x-binary"
                                 }
                                    """, response.body());
                        checkpoint.flag();
                        promise.complete();
                    })));

            return promise.future();
        }).andThen((result) -> {
            // verify uploaded file can be listed
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : null,
                                      "parentPath" : null,
                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE" ],
                                      "items" : [ {
                                        "name" : "file.bin",
                                        "parentPath" : null,
                                        "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                        "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin",
                                        "nodeType" : "ITEM",
                                        "resourceType" : "FILE",
                                        "permissions" : [ "READ", "WRITE" ],
                                        "updatedAt" : "@ignore",
                                        "contentLength" : 7864320,
                                        "contentType" : "application/x-binary"
                                      } ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testSmallThenBigFileUploadSameKey(Vertx vertx, VertxTestContext context) {
        // Regression test for issue #1594/#1604: overwriting a small file with a large (multipart) file
        // at the same key must return the large file, not the stale small one.
        Checkpoint checkpoint = context.checkpoint(3);
        WebClient client = WebClient.create(vertx);

        byte[] smallContent = new byte[1024];
        IntStream.range(0, smallContent.length).forEach(i -> smallContent[i] = (byte) i);
        byte[] bigContent = new byte[(int) (BlobWriteStream.MIN_PART_SIZE_BYTES * 1.5)];
        IntStream.range(0, bigContent.length).forEach(i -> bigContent[i] = (byte) (2 * i));

        String path = "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/overwrite.bin";

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload small file (stored as a single blob, body cached in Redis)
            client.put(serverPort, "localhost", path)
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("overwrite.bin", smallContent, "application/x-binary"),
                            context.succeeding(response -> context.verify(() -> {
                                assertEquals(200, response.statusCode());
                                checkpoint.flag();
                                promise.complete();
                            })));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // overwrite with a large file (multipart upload)
            client.put(serverPort, "localhost", path)
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("overwrite.bin", bigContent, "application/x-binary"),
                            context.succeeding(response -> context.verify(() -> {
                                assertEquals(200, response.statusCode());
                                Assertions.assertNotNull(response.getHeader(HttpHeaders.ETAG));
                                checkpoint.flag();
                                promise.complete();
                            })));

            return promise.future();
        }).andThen((result) -> {
            // read the file back - must be the large content, not the stale small one
            client.get(serverPort, "localhost", path)
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.buffer())
                    .send(context.succeeding(response -> context.verify(() -> {
                        assertEquals(200, response.statusCode());
                        assertArrayEquals(bigContent, response.body().getBytes());
                        checkpoint.flag();
                    })));
        });
    }

    @Test
    public void testBigFileEvents(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(4);
        WebClient client = WebClient.create(vertx);
        EventStream events = subscribe("""
                 {
                  "resources": [
                    {
                      "url": "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin"
                    }
                  ]
                 }
                """,
                "Api-key", "proxyKey2");

        byte[] content1 = new byte[(int) (BlobWriteStream.MIN_PART_SIZE_BYTES * 1.5)];
        byte[] content2 = new byte[content1.length];
        IntStream.range(0, content1.length).forEach(i -> {
            content1[i] = (byte) i;
            content2[i] = (byte) (2 * i);
        });
        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify no files
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name":null,
                                      "parentPath":null,
                                      "bucket":"7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url":"files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType":"FOLDER",
                                      "resourceType":"FILE",
                                      "items":[]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.bin", content1, "application/x-binary"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());

                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // update test file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.bin", content2, "application/x-binary"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());

                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).andThen((result) -> {
            // delete test file
            client.delete(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin")
                    .putHeader("Api-key", "proxyKey2")
                    .send(context.succeeding(response -> context.verify(() -> {
                        assertEquals(200, response.statusCode());

                        checkpoint.flag();
                    })));
        });
        verifyJsonNotExact("""
                {
                  "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin",
                  "action" : "CREATE",
                  "timestamp" : "@ignore",
                  "etag" : "@ignore",
                  "senderPodId" : "@ignore"
                }
                """, events.take());
        verifyJsonNotExact("""
                {
                  "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin",
                  "action" : "UPDATE",
                  "timestamp" : "@ignore",
                  "etag" : "@ignore",
                  "senderPodId" : "@ignore"
                }
                """, events.take());
        verifyJsonNotExact("""
                {
                  "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.bin",
                  "action" : "DELETE",
                  "timestamp" : "@ignore",
                  "senderPodId" : "@ignore"
                }
                """, events.take());
        events.close();
    }

    @Test
    public void testFileUploadToAppdata(Vertx vertx, VertxTestContext context) {
        // creating per-request API key with proxyKey1 as originator
        // and proxyKey2 caller
        ApiKeyData projectApiKeyData = apiKeyStore.getApiKeyData("proxyKey1", null).result();
        ApiKeyData apiKeyData2 = new ApiKeyData();
        apiKeyData2.setOriginalKey(projectApiKeyData.getOriginalKey());
        // set deployment ID for proxyKey2
        apiKeyData2.setSourceDeployment("EPM-RTC-RAIL");
        apiKeyStore.assignPerRequestApiKey(apiKeyData2);

        String apiKey2 = apiKeyData2.getPerRequestKey();

        Checkpoint checkpoint = context.checkpoint(4);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify per-request key bucket and app-data
            client.get(serverPort, "localhost", "/v1/bucket")
                    .putHeader("Api-key", apiKey2)
                    .as(BodyCodec.json(Bucket.class))
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            assertEquals(new Bucket("7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                    "3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL"), response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));
            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload file to the app data folder with pre-request api key
            client.put(serverPort, "localhost", "/v1/files/3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL/file.txt")
                    .putHeader("Api-key", apiKey2)
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "file.txt",
                                              "parentPath" : "appdata/EPM-RTC-RAIL",
                                              "bucket" : "3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST",
                                              "url" : "files/3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL/file.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-GPT",
                                              "contentLength" : 17,
                                              "contentType" : "text/custom"
                                            }
                                            """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify that proxyKey2 can't upload files to the app data with own api-key
            client.put(serverPort, "localhost", "/v1/files/3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL/file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(403, response.statusCode());
                                    assertEquals("You don't have an access to: files/3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL/file.txt",
                                            response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).andThen((result) -> {
            // verify uploaded file can be listed by bucket owner
            client.get(serverPort, "localhost", "/v1/metadata/files/3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL/?permissions=true")
                    .putHeader("Api-key", "proxyKey1")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : "EPM-RTC-RAIL",
                                      "parentPath" : "appdata",
                                      "bucket" : "3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST",
                                      "url" : "files/3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items" : [ {
                                        "name" : "file.txt",
                                        "parentPath" : "appdata/EPM-RTC-RAIL",
                                        "bucket" : "3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST",
                                        "url" : "files/3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL/file.txt",
                                        "nodeType" : "ITEM",
                                        "resourceType" : "FILE",
                                        "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                        "updatedAt" : "@ignore",
                                        "contentLength" : 0,
                                        "contentType" : "text/custom"
                                      } ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testDownloadSharedFile(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(3);
        WebClient client = WebClient.create(vertx);

        // creating per-request API key with proxyKey2 as originator
        // and proxyKey1 caller
        ApiKeyData projectApiKeyData = apiKeyStore.getApiKeyData("proxyKey2", null).result();
        ApiKeyData apiKeyData1 = new ApiKeyData();
        apiKeyData1.setOriginalKey(projectApiKeyData.getOriginalKey());
        // set deployment ID for proxyKey1
        apiKeyData1.setSourceDeployment("EPM-RTC-GPT");
        apiKeyData1.setAttachedFiles(Map.of("files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt", new AutoSharedData(ResourceAccessType.READ_ONLY)));
        apiKeyStore.assignPerRequestApiKey(apiKeyData1);

        String apiKey1 = apiKeyData1.getPerRequestKey();

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // proxyKey2 uploads file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "file.txt",
                                              "parentPath" : "folder1",
                                              "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                              "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-RAIL",
                                              "contentLength" : 17,
                                              "contentType" : "text/plan"
                                            }
                                            """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify caller can't download shared file with own api-key
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", "proxyKey1")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(403, response.statusCode());
                            assertEquals("You don't have an access to: files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt", response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).andThen((result) -> {
            // verify pre-request api key can download shared file
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", apiKey1)
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            assertEquals(TEST_FILE_CONTENT, response.body());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testDownloadFileWithinSharedFolder(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(3);
        WebClient client = WebClient.create(vertx);

        // creating per-request API key with proxyKey2 as originator
        // and proxyKey1 caller
        ApiKeyData projectApiKeyData = apiKeyStore.getApiKeyData("proxyKey2", null).result();
        ApiKeyData apiKeyData1 = new ApiKeyData();
        apiKeyData1.setOriginalKey(projectApiKeyData.getOriginalKey());
        // set deployment ID for proxyKey1
        apiKeyData1.setSourceDeployment("EPM-RTC-GPT");
        apiKeyData1.setAttachedFolders(Map.of("files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/", new AutoSharedData(ResourceAccessType.READ_ONLY)));
        apiKeyStore.assignPerRequestApiKey(apiKeyData1);

        String apiKey1 = apiKeyData1.getPerRequestKey();

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // proxyKey2 uploads file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "file.txt",
                                              "parentPath" : "folder1",
                                              "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                              "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-RAIL",
                                              "contentLength" : 17,
                                              "contentType" : "text/plan"
                                            }
                                            """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify caller can't download shared file with own api-key
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", "proxyKey1")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(403, response.statusCode());
                            assertEquals("You don't have an access to: files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt", response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).andThen((result) -> {
            // verify pre-request api key can download shared file
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", apiKey1)
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            assertEquals(TEST_FILE_CONTENT, response.body());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testFileDownload(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(2);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "file.txt",
                                              "parentPath" : "folder1",
                                              "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                              "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-RAIL",
                                              "contentLength" : 17,
                                              "contentType" : "text/plan"
                                            }
                                            """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).andThen((result) -> {
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            assertEquals(TEST_FILE_CONTENT, response.body());
                            assertEquals(TEST_FILE_ETAG, response.headers().get(HttpHeaders.ETAG));
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testListFileWithFolder(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(4);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify no files
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : null,
                                      "parentPath" : null,
                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items" : [ ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file1
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "file.txt",
                                              "parentPath" : null,
                                              "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                              "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-RAIL",
                                              "contentLength" : 17,
                                              "contentType" : "text/custom"
                                            }
                                            """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file2
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "file.txt",
                                              "parentPath" : "folder1",
                                              "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                              "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/file.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-RAIL",
                                              "contentLength" : 17,
                                              "contentType" : "text/custom"
                                            }
                                            """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).andThen((result) -> {
            // verify uploaded files can be listed
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : null,
                                      "parentPath" : null,
                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items" : [ {
                                        "name" : "file.txt",
                                        "parentPath" : null,
                                        "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                        "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/file.txt",
                                        "nodeType" : "ITEM",
                                        "resourceType" : "FILE",
                                        "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                        "updatedAt" : "@ignore",
                                        "contentLength" : 0,
                                        "contentType" : "text/custom"
                                      }, {
                                        "name" : "folder1",
                                        "parentPath" : null,
                                        "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                        "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/folder1/",
                                        "nodeType" : "FOLDER",
                                        "resourceType" : "FILE",
                                        "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                        "items" : null
                                      } ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testListFileWithDefaultContentType(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(3);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify no files
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : null,
                                      "parentPath" : null,
                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items" : [ ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file1
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/image.png")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("filename", TEST_FILE_CONTENT, "binary/octet-stream"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                                    {
                                                      "name" : "image.png",
                                                      "parentPath" : null,
                                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/image.png",
                                                      "nodeType" : "ITEM",
                                                      "resourceType" : "FILE",
                                                      "createdAt" : "@ignore",
                                                      "updatedAt" : "@ignore",
                                                      "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                                      "author" : "EPM-RTC-RAIL",
                                                      "contentLength" : 17,
                                                      "contentType" : "binary/octet-stream"
                                                    }
                                                    """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).andThen((result) -> {
            // verify uploaded files can be listed
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/?permissions=true")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name" : null,
                                      "parentPath" : null,
                                      "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType" : "FOLDER",
                                      "resourceType" : "FILE",
                                      "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                      "items" : [ {
                                        "name" : "image.png",
                                        "parentPath" : null,
                                        "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                        "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/image.png",
                                        "nodeType" : "ITEM",
                                        "resourceType" : "FILE",
                                        "permissions" : [ "READ", "WRITE", "SHARE", "SHARE_LIST" ],
                                        "updatedAt" : "@ignore",
                                        "contentLength" : 0,
                                        "contentType" : "image/png"
                                      } ]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testFileDelete(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(3);
        WebClient client = WebClient.create(vertx);

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload test file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("test_file.txt", TEST_FILE_CONTENT),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    verifyJsonNotExact("""
                                            {
                                              "name" : "test_file.txt",
                                              "parentPath" : null,
                                              "bucket" : "7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                              "url" : "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt",
                                              "nodeType" : "ITEM",
                                              "resourceType" : "FILE",
                                              "createdAt" : "@ignore",
                                              "updatedAt" : "@ignore",
                                              "etag" : "\\"ac79653edeb65ab5563585f2d5f14fe9\\"",
                                              "author" : "EPM-RTC-RAIL",
                                              "contentLength" : 17,
                                              "contentType" : "text/plan"
                                            }
                                            """, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // delete file
            client.delete(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).andThen((mapper) -> {
            // try to download deleted file
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(404, response.statusCode());
                            checkpoint.flag();
                        });
                    }));
        });
    }


    @Test
    public void testIfMatch(Vertx vertx, VertxTestContext context) {
        Checkpoint checkpoint = context.checkpoint(8);
        WebClient client = WebClient.create(vertx);
        String newContent = "NEW CONTENT";
        String newEtag = "\"bb6ed8b95d44dba4f8e4a99ebaca9a00\"";

        Future.succeededFuture().compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify no files
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name":null,
                                      "parentPath":null,
                                      "bucket":"7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url":"files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/",
                                      "nodeType":"FOLDER",
                                      "resourceType":"FILE",
                                      "items":[]
                                    }
                                    """, response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload a test file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("test_file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    assertEquals(TEST_FILE_ETAG, response.getHeader(HttpHeaders.ETAG));
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // upload a test file
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader(HttpHeaders.IF_NONE_MATCH, "*")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("test_file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(412, response.statusCode());
                                    assertEquals("Resource already exists", response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // update the test file with incorrect ETag
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader(HttpHeaders.IF_MATCH, "123")
                    .sendMultipartForm(generateMultipartForm("test_file.txt", TEST_FILE_CONTENT, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(412, response.statusCode());
                                    assertTrue(response.bodyAsString().startsWith("If-match condition is failed for etag"));
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose(mapper -> {
            Promise<Void> promise = Promise.promise();
            // get the test file with incorrect ETag
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader(HttpHeaders.IF_MATCH, "123")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(412, response.statusCode());
                            assertTrue(response.body().startsWith("If-match condition is failed for etag"));
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose(mapper -> {
            Promise<Void> promise = Promise.promise();
            // get the test file with incorrect If Non Match ETag
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader(HttpHeaders.IF_NONE_MATCH, TEST_FILE_ETAG)
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(304, response.statusCode());
                            assertEquals(TEST_FILE_ETAG, response.getHeader(HttpHeaders.ETAG));
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose(mapper -> {
            Promise<Void> promise = Promise.promise();
            // get the test file with correct ETag
            client.get(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader(HttpHeaders.IF_MATCH, TEST_FILE_ETAG)
                    .as(BodyCodec.string())
                    .send(
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    assertEquals(TEST_FILE_CONTENT, response.body());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // update the test file with correct ETag
            client.put(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader(HttpHeaders.IF_MATCH, TEST_FILE_ETAG)
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("test_file.txt", newContent, "text/custom"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    assertEquals(newEtag, response.getHeader(HttpHeaders.ETAG));
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // verify uploaded file is listed with new etag
            client.get(serverPort, "localhost", "/v1/metadata/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            verifyJsonNotExact("""
                                    {
                                      "name":"test_file.txt",
                                      "parentPath":null,
                                      "bucket":"7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt",
                                      "url":"files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt",
                                      "nodeType":"ITEM",
                                      "resourceType":"FILE",
                                      "createdAt":"@ignore",
                                      "updatedAt":"@ignore",
                                      "etag":"\\"bb6ed8b95d44dba4f8e4a99ebaca9a00\\"",
                                      "contentLength":11,
                                      "contentType":"text/custom",
                                      "author": "EPM-RTC-RAIL"
                                    }
                                    """, response.body());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).compose((mapper) -> {
            Promise<Void> promise = Promise.promise();
            // delete the test file with incorrect ETag
            client.delete(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader(HttpHeaders.IF_MATCH, TEST_FILE_ETAG)
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(412, response.statusCode());
                            assertTrue(response.bodyAsString().startsWith("If-match condition is failed for etag"));
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));

            return promise.future();
        }).andThen((result) -> {
            // delete the test file with correct ETag
            client.delete(serverPort, "localhost", "/v1/files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/test_file.txt")
                    .putHeader("Api-key", "proxyKey2")
                    .putHeader(HttpHeaders.IF_MATCH, newEtag)
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(200, response.statusCode());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    @Test
    public void testAdminRightsNotInheritedByPerRequestKey(Vertx vertx, VertxTestContext context) {
        ApiKeyData adminAppKey = createAdminAppKey();
        apiKeyStore.assignPerRequestApiKey(adminAppKey);

        Checkpoint checkpoint = context.checkpoint(4);
        WebClient client = WebClient.create(vertx);

        String fileUrl = "/v1/files/3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/file.txt";
        Future.succeededFuture().compose((mapper) -> {
            // Create a file using proxy key1
            Promise<Void> promise = Promise.promise();
            client.put(serverPort, "localhost", fileUrl)
                    .putHeader("Api-key", "proxyKey1")
                    .as(BodyCodec.string())
                    .sendMultipartForm(generateMultipartForm("file.txt", TEST_FILE_CONTENT, "text/plain"),
                            context.succeeding(response -> {
                                context.verify(() -> {
                                    assertEquals(200, response.statusCode());
                                    checkpoint.flag();
                                    promise.complete();
                                });
                            })
                    );
            return promise.future();
        }).compose((mapper) -> {
            // Verify that admin doesn't have read access to the file
            Promise<Void> promise = Promise.promise();
            client.get(serverPort, "localhost", fileUrl)
                    .putHeader("Authorization", "admin")
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(403, response.statusCode());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));
            return promise.future();
        }).compose((mapper) -> {
            // Verify that a per-request key has access to the appdata inside admin's bucket
            Promise<Void> promise = Promise.promise();
            client.get(serverPort, "localhost", "/v1/metadata/files/4X25dj1mja51jykqxsXnCH/appdata/testapp/")
                    .putHeader("Api-key", adminAppKey.getPerRequestKey())
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(404, response.statusCode());
                            checkpoint.flag();
                            promise.complete();
                        });
                    }));
            return promise.future();
        }).andThen((mapper) -> {
            // Ensure that a per-request key derived from admin key does not grant access to the file
            client.get(serverPort, "localhost", fileUrl)
                    .putHeader("Api-key", adminAppKey.getPerRequestKey())
                    .as(BodyCodec.string())
                    .send(context.succeeding(response -> {
                        context.verify(() -> {
                            assertEquals(403, response.statusCode());
                            checkpoint.flag();
                        });
                    }));
        });
    }

    private static MultipartForm generateMultipartForm(String fileName, String content) {
        return generateMultipartForm(fileName, content, "text/plan");
    }

    private static MultipartForm generateMultipartForm(String fileName, String content, String contentType) {
        return MultipartForm.create().textFileUpload("attachment", fileName, Buffer.buffer(content), contentType);
    }

    private static MultipartForm generateMultipartForm(String fileName, byte[] content, String contentType) {
        return MultipartForm.create().binaryFileUpload("attachment", fileName, Buffer.buffer(content), contentType);
    }
}
