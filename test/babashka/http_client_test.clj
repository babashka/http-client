(ns babashka.http-client-test
  (:require
   [babashka.fs :as fs]
   [babashka.http-client :as http]
   [babashka.http-client.interceptors :as i]
   [babashka.http-client.internal.version :as iv]
   [borkdude.deflet :refer [deflet]]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [org.httpkit.server :as server])
  (:import
   [clojure.lang ExceptionInfo]
   [java.net.http HttpRequest$BodyPublishers]
   [javax.net.ssl SSLContext]))

(set! *warn-on-reflection* false) ;; only in this test namespace

(def !server (atom nil))

(defn- json-response [m]
  {:status 200
   :headers {"content-type" "application/json"}
   :body (json/generate-string m)})

(defn- gzip [^String s]
  (let [baos (java.io.ByteArrayOutputStream.)]
    (with-open [out (java.util.zip.GZIPOutputStream. baos)]
      (.write out (.getBytes s "UTF-8")))
    (.toByteArray baos)))

(defn run-server []
  (let [server
        (server/run-server
         (fn [{:keys [uri body] :as req}]
           (case uri
             ;; echoes the headers the client sent, like httpbin.org/get
             "/get" (json-response {:headers (:headers req)})
             ;; like httpbin.org/bearer
             "/bearer" (if-let [token (some->> (get (:headers req) "authorization")
                                               (re-find #"^Bearer (.+)$")
                                               second)]
                         (json-response {:authenticated true :token token})
                         {:status 401 :body "401 Unauthorized"})
             ;; always responds gzipped, so decompression is exercised
             "/gzip" {:status 200
                      :headers {"content-type" "application/json"
                                "content-encoding" "gzip"}
                      :body (gzip (json/generate-string {:items [{:name "http-client"}]}))}
             ;; like httpbin.org/redirect-to?url=...
             "/redirect-to" {:status 302
                             :headers {"location" (second (str/split (str (:query-string req)) #"url="))}
                             :body ""}
             ;; like httpbingo.org/redirect/n, hops to /get via /redirect/(dec n)
             (if-let [n (some-> (re-find #"^/redirect/(\d+)$" uri) second Long/parseLong)]
               {:status 302
                :headers {"location" (if (> n 1)
                                       (str "/redirect/" (dec n))
                                       "/get")}
                :body ""}
               (let [status (Long/valueOf (subs uri 1))
                   json? (some-> req :headers (get "accept") (str/includes? "application/json"))]
               (case status
                 200 (let [body (if json?
                                  (json/generate-string {:code 200})
                                  (if body body
                                      "200 OK"))]
                       {:status 200
                        :body body})
                 404 {:status 404
                      :body "404 Not Found"}
                 302 {:status 302
                      :headers {"location" "/200"}}
                 {:status status
                  :body (str status)})))))
         {:port 12233
          :legacy-return-value? false})]
    (reset! !server server)))

(defn stop-server []
  (server/server-stop! @!server))

(defn my-test-fixture [f]
  (println "Spinning up server")
  (run-server)
  (f)
  (println "Tearing down server")
  (stop-server))

(clojure.test/use-fixtures :once my-test-fixture)

;; reload client so we're not testing the built-in namespace in bb

(require '[babashka.http-client.interceptors :as interceptors] :reload
         '[babashka.http-client :as http] :reload)

(defmethod clojure.test/report :begin-test-var [m]
  (println "===" (-> m :var meta :name))
  (println))

(deftest get-test
  (is (str/includes? (:body (http/get "http://localhost:12233/200"))
                     "200"))
  (is (= 200
         (-> (http/get "http://localhost:12233/200"
                       {:headers {"Accept" "application/json"}})
             :body
             (json/parse-string true)
             :code)))
  (testing "query params"
    (is (= {:foo1 "bar1", :foo2 "bar2", :foo3 "bar3", :not-string "42", :namespaced/key "foo"}
           (-> (http/get "https://postman-echo.com/get" {:query-params {"foo1" "bar1" "foo2" "bar2" :foo3 "bar3" :not-string 42 :namespaced/key "foo"}})
               :body
               (json/parse-string true)
               :args)))
    (is (= {:foo1 ["bar1" "bar2"]}
           (-> (http/get "https://postman-echo.com/get" {:query-params {"foo1" ["bar1" "bar2"]}})
               :body
               (json/parse-string true)
               :args))))
  (testing "can pass uri"
    (is (= 200
           (-> (http/get (java.net.URI. "http://localhost:12233/200")
                         {:headers {"Accept" "application/json"}})
               :body
               (json/parse-string true)
               :code)))))

(deftest delete-test
  (is (= 200 (:status (http/delete "https://postman-echo.com/delete")))))

(deftest no-content-length-without-body-test
  ;; JDK-8283544 makes a plain GET send `Content-Length: 0` before JDK 19 and 17.0.18
  (when (let [[feature _ update] (map #(Long/parseLong %) (re-seq #"\d+" (System/getProperty "java.version")))]
          (or (>= feature 19)
              (and (= 17 feature) (>= (or update 0) 18))))
    (doseq [request [http/get http/delete]]
      (is (not (contains? (-> (request "http://localhost:12233/get")
                              :body
                              (json/parse-string true)
                              :headers)
                          :content-length))))))

(deftest head-test
  (is (= 200 (:status (http/head "https://postman-echo.com/head"))))
  ;; github apparently sets encoding despite HEAD request, which returns empty
  ;; body and then causes GZIP error
  (is (= 200 (:status (http/head "https://github.com/babashka/http-client")))))

(deftest post-test
  (is (subs (:body (http/post "https://postman-echo.com/post"))
            0 10))
  (is (str/includes?
       (:body (http/post "https://postman-echo.com/post"
                         {:body "From Clojure"}))
       "From Clojure"))
  (testing "text file body"
    (is (str/includes?
         (:body (http/post "https://postman-echo.com/post"
                           {:body (io/file "README.md")}))
         "babashka")))
  (testing "binary file body"
    (let [file-bytes (fs/read-all-bytes (io/file "icon.png"))
          body1 (:body (http/post "http://localhost:12233/200"
                                  {:body (io/file "icon.png")
                                   :as :bytes}))
          body2 (:body (http/post "http://localhost:12233/200"
                                  {:body (fs/path "icon.png")
                                   :as :bytes}))]
      (is (java.util.Arrays/equals file-bytes body1))
      (is (java.util.Arrays/equals file-bytes body2))))
  (testing "JSON body"
    (let [response (http/post "https://postman-echo.com/post"
                              {:headers {"Content-Type" "application/json"}
                               :body (json/generate-string {:a "foo"})})
          body (:body response)
          body (json/parse-string body true)
          json (:json body)]
      (is (= {:a "foo"} json))))
  (testing "stream body"
    (is (str/includes?
         (:body (http/post "https://postman-echo.com/post"
                           {:body (io/input-stream "README.md")}))
         "babashka")))
  (testing "HttpRequest$BodyPublisher body"
    (let [body (:body (http/post "https://postman-echo.com/post"
                                 {:body (HttpRequest$BodyPublishers/fromPublisher
                                          (HttpRequest$BodyPublishers/ofInputStream
                                            (reify java.util.function.Supplier
                                              (get [_this] (io/input-stream "README.md"))))
                                          (.length (io/file "README.md")))}))
          {:keys [data headers]} (json/parse-string body true)]
      (is (= (str (fs/size "README.md")) (:content-length headers)))
      (is (= (slurp "README.md") data))))
  (testing "form-params"
    (let [body (:body (http/post "https://postman-echo.com/post"
                                 {:form-params {"name" "Michiel Borkent"
                                                :location "NL"
                                                :this-isnt-a-string 42}}))
          body (json/parse-string body true)
          headers (:headers body)
          content-type (:content-type headers)]
      (is (= "application/x-www-form-urlencoded" content-type))))
  ;; TODO:
  #_(testing "multipart"
      (testing "posting file"
        (let [tmp-file (java.io.File/createTempFile "foo" "bar")
              _ (spit tmp-file "Michiel Borkent")
              _ (.deleteOnExit tmp-file)
              body (:body (client/post "https://postman-echo.com/post"
                                       {:multipart [{:name "file"
                                                     :content (io/file tmp-file)}
                                                    {:name "filename" :content (.getPath tmp-file)}
                                                    ["file2" (io/file tmp-file)]]}))
              body (json/parse-string body true)
              headers (:headers body)
              content-type (:content-type headers)]
          (is (str/starts-with? content-type "multipart/form-data"))
          (is (:files body))
          (is (str/includes? (-> body :form :filename) "foo"))
          (prn body)))))

(deftest patch-test
  (is (str/includes?
       (:body (http/patch "https://postman-echo.com/patch"
                          {:body "hello"}))
       "hello")))

(deftest put-test
  (is (str/includes?
       (:body (http/put "https://postman-echo.com/put"
                        {:body "hello"}))
       "hello")))

(deftest basic-auth-test
  (is (re-find #"authenticated.*true"
               (:body
                (http/get "https://postman-echo.com/basic-auth"
                          {:basic-auth ["postman" "password"]})))))

(deftest oauth-token-test
  (let [token "qwertyuiop"
        response (http/get "http://localhost:12233/bearer" {:oauth-token token})
        resp-body (-> response :body (json/parse-string true))]
    (is (= 200 (:status response)))
    (is (:authenticated resp-body))
    (is (= token (:token resp-body)))))

(deftest get-response-object-test
  (let [response (http/get "http://localhost:12233/200")]
    (is (map? response))
    (is (= 200 (:status response)))
    (is (= "200 OK" (:body response)))
    (is (string? (get-in response [:headers "server"]))))

  (testing "response object as stream"
    (let [response (http/get "http://localhost:12233/200" {:as :stream})]
      (is (map? response))
      (is (= 200 (:status response)))
      (is (instance? java.io.InputStream (:body response)))
      (is (= "200 OK" (slurp (:body response))))
      (is (instance? java.net.URI (:uri response)))))

  (testing "response object with following redirect"
    (let [response (http/get (str "http://localhost:12233/redirect/" 2))
          uri (:uri response)]
      (is (= "http://localhost:12233/get" (str uri)))
      (is (map? response))
      (is (= 200 (:status response)))))

  (testing "response object without fully following redirects"
    ;; (System/getProperty "jdk.httpclient.redirects.retrylimit" "0")
    (let [response (http/get "http://localhost:12233/redirect-to?url=https://www.example.org"
                             {:client (http/client {:follow-redirects :never})})]
      (is (map? response))
      (is (= 302 (:status response)))
      (is (= "" (:body response)))
      (is (= "https://www.example.org" (get-in response [:headers "location"])))
      (is (empty? (:redirects response))))))

(deftest accept-header-test
  (is (= 200
         (-> (http/get "http://localhost:12233/200"
                       {:accept :json})
             :body
             (json/parse-string true)
             :code))))

(deftest url-encode-query-params-test
  (is (= {"my query param?" "hello there"
          "q" "foo & bar"}
         (-> (http/get "https://postman-echo.com/get" {:query-params {"my query param?" "hello there"
                                                                      :q "foo & bar"}})
             :body
             (json/parse-string)
             (get "args")))))

(deftest request-uri-test
  (is (= 200 (:status (http/head "http://localhost:12233/200"))))
  (is (= 200 (:status (http/head {:scheme "http"
                                  :host "localhost"
                                  :port 12233
                                  :path "/200"}))))
  (is (= 200 (:status (http/head (java.net.URI. "http://localhost:12233/200"))))))

;; (deftest download-binary-file-as-stream-test
;;   (testing "download image"
;;     (let [tmp-file (java.io.File/createTempFile "icon" ".png")]
;;       (.deleteOnExit tmp-file)
;;       (io/copy (:body (client/get "https://github.com/babashka/babashka/raw/master/logo/icon.png" {:as :stream}))
;;                tmp-file)
;;       (is (= (.length (io/file "test" "icon.png"))
;;              (.length tmp-file)))))
;;   (testing "download image with response headers"
;;     (let [tmp-file (java.io.File/createTempFile "icon" ".png")]
;;       (.deleteOnExit tmp-file)
;;       (let [resp (client/get "https://github.com/babashka/babashka/raw/master/logo/icon.png" {:as :stream})]
;;         (is (= 200 (:status resp)))
;;         (io/copy (:body resp) tmp-file))
;;       (is (= (.length (io/file "test" "icon.png"))
;;              (.length tmp-file)))))
;;   (testing "direct bytes response"
;;     (let [tmp-file (java.io.File/createTempFile "icon" ".png")]
;;       (.deleteOnExit tmp-file)
;;       (let [resp (client/get "https://github.com/babashka/babashka/raw/master/logo/icon.png" {:as :bytes})]
;;         (is (= 200 (:status resp)))
;;         (is (= (Class/forName "[B") (class (:body resp))))
;;         (io/copy (:body resp) tmp-file)
;;         (is (= (count (:body resp))
;;                (.length (io/file "test" "icon.png"))
;;                (.length tmp-file)))))))

(deftest stream-test
  ;; This test aims to test what is tested manually as follows:
  ;; - from https://github.com/enkot/SSE-Fake-Server: npm install sse-fake-server
  ;; - start with: PORT=1668 node fakeserver.js
  ;; - ./bb '(let [resp (client/get "http://localhost:1668/stream" {:as :stream}) body (:body resp) proc (:process resp)] (prn (take 1 (line-seq (io/reader body)))) (.destroy proc))'
  ;; ("data: Stream Hello!")
  (let [server (java.net.ServerSocket. 1668)
        port (.getLocalPort server)]
    (future (try (with-open
                  [socket (.accept server)
                   out (io/writer (.getOutputStream socket))]
                   (binding [*out* out]
                     (println "HTTP/1.1 200 OK")
                     (println "Content-Type: text/event-stream")
                     (println "Connection: keep-alive")
                     (println)
                     (try (loop []
                            (println "data: Stream Hello!")
                            (Thread/sleep 20)
                            (recur))
                          (catch Exception _ nil))))
                 (catch Exception e
                   (prn e))))
    (let [resp (http/get (str "http://localhost:" port)
                         {:as :stream})
          status (:status resp)
          headers (:headers resp)
          body (:body resp)]
      (is (= 200 status))
      (is (= "text/event-stream" (get headers "content-type")))
      (is (= (repeat 2 "data: Stream Hello!") (take 2 (line-seq (io/reader body)))))
      (is (= (repeat 10 "data: Stream Hello!") (take 10 (line-seq (io/reader body))))))))

(deftest exceptional-status-test
  (testing "should throw"
    (let [ex (is (thrown? ExceptionInfo (http/get "http://localhost:12233/404")))
          response (ex-data ex)]
      (is (= 404 (:status response)))))
  (testing "should throw when streaming based on status code"
    (let [ex (is (thrown? ExceptionInfo (http/get "http://localhost:12233/404" {:throw true
                                                                                :as :stream})))
          response (ex-data ex)]
      (is (= 404 (:status response)))
      (is (= "404 Not Found" (slurp (:body response))))))
  (testing "should not throw"
    (let [response (http/get "http://localhost:12233/404" {:throw false})]
      (is (= 404 (:status response))))))

(deftest empty-compressed-body-test
  (doseq [encoding ["gzip" "deflate"]]
    (testing encoding
      (is (= {:status 304 :body ""}
             (-> (http/get "http://localhost:12233/304"
                           {:throw false
                            :client (fn [_req]
                                      {:status 304
                                       :headers {"content-encoding" encoding}
                                       :body (java.io.ByteArrayInputStream. (byte-array 0))})})
                 (select-keys [:status :body])))))))

(deftest compressed-test
  (let [resp (http/get "http://localhost:12233/gzip"
                       {:headers {"Accept-Encoding" ["gzip" "deflate"]}})]
    (is (= "gzip" (get-in resp [:headers "content-encoding"])))
    (is (-> resp :body (json/parse-string true) :items)))
  (testing ":decompress-body false returns the compressed bytes"
    (let [{:keys [body]} (http/get "http://localhost:12233/gzip" {:as :bytes :decompress-body false})]
      (is (-> (java.io.ByteArrayInputStream. body)
              (java.util.zip.GZIPInputStream.)
              slurp
              (json/parse-string true)
              :items)))))

(deftest close-body-when-decompression-fails-test
  (doseq [[encoding content] [["gzip" "not gzip"]
                              ["deflate" "x"]]]
    (testing encoding
      (let [body (java.io.BufferedInputStream.
                  (java.io.ByteArrayInputStream. (.getBytes ^String content)))]
        (is (thrown? java.io.IOException
                     (http/get "http://localhost:12233/200"
                               {:client (fn [_req]
                                          {:status 200
                                           :headers {"content-encoding" encoding}
                                           :body body})})))
        (is (thrown-with-msg? java.io.IOException #"closed" (.read body)))))))

(deftest default-client-test
  (let [resp (http/get "http://localhost:12233/get")
        headers (-> resp :body (json/parse-string true) :headers)]
    (is (= "*/*" (:accept headers)))
    ;; repeated header values are joined with "," or "\n" depending on the JDK
    (is (= ["gzip" "deflate"] (str/split (:accept-encoding headers) #"[,\s]+")))
    (is (= (str "babashka.http-client/" iv/version) (:user-agent headers)))))

(deftest client-request-opts-test
  (let [client (http/client {:request {:headers {"x-my-header" "yolo"}}})
        resp (http/get "https://postman-echo.com/get"
                       {:client client})
        header (-> resp :body (json/parse-string true) :headers :x-my-header)]
    (is (= "yolo" header))
    (let [resp (http/get "https://postman-echo.com/get"
                         {:client client :headers {"x-my-header" "dude"}})
          header (-> resp :body (json/parse-string true) :headers :x-my-header)]
      (is (= "dude" header)))))

(deftest header-with-keyword-key-test
  (is (= 200
         (-> (http/get "http://localhost:12233/200"
                       {:headers {:accept "application/json"}})
             :body
             (json/parse-string true)
             :code)))
  (is (= 200
         (-> (http/get "http://localhost:12233/200"
                       {:headers {"Accept" "application/json"}})
             :body
             (json/parse-string true)
             :code)))
  (is (= 200
         (-> (http/get "http://localhost:12233/200"
                       {:headers {"accept" "application/json"}})
             :body
             (json/parse-string true)
             :code)))
  (is (= 200
         (-> (http/get "http://localhost:12233/200"
                       {:accept :json})
             :body
             (json/parse-string true)
             :code))))

(deftest follow-redirects-test
  (testing "default behaviour of following redirects automatically"
    (is (= 200 (:status (http/get "http://localhost:12233/302")))))

  (testing "follow redirects set to false"
    (is (= 302 (:status (http/get "http://localhost:12233/302" {:client (http/client {:follow-redirects false})}))))))

(deftest interceptor-test
  (let [json-interceptor
        {:name ::json
         :description
         "A request with `:as :json` will automatically get the
         \"application/json\" accept header and the response is decoded as JSON."
         :request (fn [request]
                    (if (= :json (:as request))
                      (-> (assoc-in request [:headers :accept] "application/json")
                          ;; Read body as :string
                          ;; Mark request as amenable to json decoding
                          (assoc :as :string ::json true))
                      request))
         :response (fn [response]
                     (if (get-in response [:request ::json])
                       (update response :body #(json/parse-string % true))
                       response))}
        ;; Add json interceptor add beginning of chain
        ;; It will be the first to see the request and the last to see the response
        interceptors (cons json-interceptor interceptors/default-interceptors)]
    (testing "interceptors on request"
      (let [resp (http/get "http://localhost:12233/200"
                           {:interceptors interceptors
                            :as :json})]
        (is (= 200 (-> resp :body
                       ;; response as JSON
                       :code)))))
    (testing "interceptors on client"
      (let [client (http/client (assoc-in http/default-client-opts
                                          [:request :interceptors] interceptors))
            resp (http/get "http://localhost:12233/200"
                           {:client client
                            :as :json})]
        (is (= 200 (-> resp :body
                       ;; response as JSON
                       :code)))))))

(deftest multipart-test
  (let [uuid (.toString (java.util.UUID/randomUUID))
        _ (spit (doto (io/file ".test-data")
                  (.deleteOnExit)) uuid)
        resp (http/post "https://postman-echo.com/post"
                        {:multipart [{:name "title" :content "My Awesome Picture"}
                                     {:name "Content/type" :content "image/jpeg"}
                                     {:name "foo.txt" :part-name "eggplant" :content "Eggplants"}
                                     {:name "file" :content (io/file ".test-data") :file-name "dude"}]})
        resp-body (:body resp)
        resp-body (json/parse-string resp-body true)
        headers (:headers resp-body)]
    (is (str/starts-with? (:content-type headers) "multipart/form-data; boundary=babashka_http_client_Boundary"))
    (is (some? (:dude (:files resp-body))))
    (is (= "My Awesome Picture" (-> resp-body :form :title)))))

(deftest async-test
  (deflet
    (def async-resp (http/get "http://localhost:12233/200" {:async true}))
    (is (instance? java.util.concurrent.CompletableFuture async-resp))
    (is (= 200 (:status @async-resp)))
    (def async-resp (http/get "http://localhost:12233/200" {:async true
                                                            :async-then (fn [resp]
                                                                          (:status resp))}))
    (is (= 200 @async-resp))
    (def async-resp (http/get "http://localhost:12233/422" {:async true}))
    (def _ex (is (thrown-with-msg? java.util.concurrent.ExecutionException
                                   #"^clojure.lang.ExceptionInfo: Exceptional status code: 422 "
                                   @async-resp)))
    (def async-resp (http/get "http://localhost:12233/404" {:async true
                                                            :async-then (fn [resp]
                                                                          (:status resp))
                                                            :async-catch (fn [e]
                                                                           (:ex-data e))}))
    (is (= 404 (:status @async-resp)))))

(deftest ssl-context-test
  ;; keystore was generated with:
  ;; keytool -keystore keystore.p12 -genkey -alias client -keyalg RSA
  ;; name: Michiel Borkent
  (is (not= (SSLContext/getDefault)
            (.sslContext (:client (http/client {:ssl-context {:key-store "test/keystore.p12"
                                                              :key-store-pass "bbrocks"
                                                              :trust-store "test/keystore.p12"
                                                              :trust-store-pass "bbrocks"}}))))))

(deftest proxy-selector
  (is (instance? java.net.ProxySelector
                 (http/->ProxySelector {:host "clojure.org"
                                        :port 1337})))
  (testing "a ProxySelector is passed through"
    (is (instance? java.net.ProxySelector
                   (http/->ProxySelector
                    (http/->ProxySelector {:host "clojure.org"
                                           :port 1337})))))
  (testing "a function selects a proxy per request"
    (let [^java.net.ProxySelector selector
          (http/->ProxySelector (fn [^java.net.URI uri]
                                  (when (= (.getScheme uri) "http")
                                    {:host "www.example.org"
                                     :port 128})))
          proxies-for-http (.select selector (java.net.URI. "http://www.example.org"))
          proxies-for-https (.select selector (java.net.URI. "https://www.example.org"))]
      (is (= (count proxies-for-http) (count proxies-for-https) 1))
      (is (= (.type ^java.net.Proxy (get proxies-for-http 0)) java.net.Proxy$Type/HTTP))
      (is (= (.address ^java.net.Proxy (get proxies-for-http 0))
             (java.net.InetSocketAddress. "www.example.org" 128)))
      (testing "returning nil connects directly"
        (is (= (.type ^java.net.Proxy (get proxies-for-https 0)) java.net.Proxy$Type/DIRECT)))))
  (testing "a map always selects the same proxy"
    (let [^java.net.ProxySelector selector (http/->ProxySelector {:host "127.0.0.1"
                                                                  :port 8081})
          selected (.select selector (java.net.URI. "http://www.example.org"))]
      (is (= (count selected) 1))
      (is (= (.type ^java.net.Proxy (selected 0)) java.net.Proxy$Type/HTTP))
      (is (= (.address ^java.net.Proxy (selected 0)) (java.net.InetSocketAddress. "127.0.0.1" 8081)))))
  (testing ":direct ignores host and port"
    (let [^java.net.ProxySelector selector (http/->ProxySelector {:type :direct})]
      (is (= (.type ^java.net.Proxy ((.select selector (java.net.URI. "http://www.example.org")) 0))
             java.net.Proxy$Type/DIRECT))))
  (testing "java.net.http supports HTTP proxies only"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Unsupported proxy type"
                          (http/->ProxySelector {:host "127.0.0.1" :port 8081 :type :socks}))))
  (testing "a proxy needs host and port"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #":host and :port"
                          (http/->ProxySelector {:host "127.0.0.1"})))))

(deftest proxy-connect-407-test
  (let [server (java.net.ServerSocket. 0)
        port (.getLocalPort server)]
    (future (try (loop []
                   (with-open [socket (.accept server)]
                     (let [r (io/reader (.getInputStream socket))
                           out (io/writer (.getOutputStream socket))]
                       (dorun (take-while seq (repeatedly #(.readLine r))))
                       (.write out "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"x\"\r\nContent-Length: 0\r\n\r\n")
                       (.flush out)))
                   (recur))
                 (catch Exception _ nil)))
    (try
      (let [client (http/client {:proxy {:host "127.0.0.1" :port port}})]
        (doseq [as [:string :bytes :stream]]
          (testing (str "a 407 to CONNECT returns status 407 and a nil body with :as " as)
            (let [resp (http/get "https://example.invalid/" {:client client :throw false :as as})]
              (is (= 407 (:status resp)))
              (is (nil? (:body resp)))))))
      (finally (.close server)))))

(deftest cookie-handler-test
  (testing "nil passthrough"
    (is (nil? (http/->CookieHandler nil))))
  (testing "CookiePolicy passthrough"
    (is (instance? java.net.CookieHandler (http/->CookieHandler {:policy java.net.CookiePolicy/ACCEPT_ORIGINAL_SERVER}))))
  (testing "CookieHandler passthrough"
    (is (instance? java.net.CookieHandler (http/->CookieHandler (http/->CookieHandler {:policy :accept-all})))))
  (let [test-uri (java.net.URI. "http://test.test")
        test-headers {"Set-Cookie" ["Test=Value; Domain=.test.test" "Test2=Value2; Domain=.not.test"]}]
    (testing ":original-server keyword policy"
      (let [ch (http/->CookieHandler {:policy :original-server})]
        (is (instance? java.net.CookieHandler ch))
        (.put ch test-uri test-headers)
        (is (= 1 (count (.. ch getCookieStore getCookies))))))
    (testing ":accept-all keyword policy"
      (let [ch (http/->CookieHandler {:policy :accept-all})]
        (is (instance? java.net.CookieHandler ch))
        (.put ch test-uri test-headers)
        (is (= 2 (count (.. ch getCookieStore getCookies))))))
    (testing ":accept-none keyword policy"
      (let [ch (http/->CookieHandler {:policy :accept-none})]
        (is (instance? java.net.CookieHandler ch))
        (.put ch test-uri test-headers)
        (is (zero? (count (.. ch getCookieStore getCookies))))))
    (testing "default should :accept-none"
      (let [ch (http/->CookieHandler {})]
        (is (instance? java.net.CookieHandler ch))
        (.put ch test-uri test-headers)
        (is (zero? (count (.. ch getCookieStore getCookies))))))))

(deftest ssl-parameters-test
  (is (nil? (http/->SSLParameters nil)))
  (let [params (http/->SSLParameters {:ciphers []
                                      :protocols []})]
    (is (and (instance? javax.net.ssl.SSLParameters params)
             (nil? (.getCipherSuites params))
             (nil? (.getProtocols params)))))
  (let [params (http/->SSLParameters {:ciphers ["SSL_NULL_WITH_NULL_NULL"]})]
    (is (and (instance? javax.net.ssl.SSLParameters params)
             (= "SSL_NULL_WITH_NULL_NULL" (first (.getCipherSuites params))))))
  (let [params (http/->SSLParameters {:protocols ["TLSv1"]})]
    (is (and (instance? javax.net.ssl.SSLParameters params)
             (= "TLSv1" (first (.getProtocols params))))))
  (let [params-from-opts (http/->SSLParameters {:ciphers ["SSL_NULL_WITH_NULL_NULL"]
                                                :protocols ["TLSv1"]})
        params-from-params (http/->SSLParameters params-from-opts)]
    (is (and (instance? javax.net.ssl.SSLParameters params-from-params)
             (= "SSL_NULL_WITH_NULL_NULL" (first (.getCipherSuites params-from-params)))
             (= "TLSv1" (first (.getProtocols params-from-params)))))))

(deftest executor-test
  (testing "nil passthrough"
    (is nil? (http/->Executor nil)))
  (testing "Executor passthrough"
    (let [ex (java.util.concurrent.Executors/newSingleThreadExecutor)]
      (is (= ex (http/->Executor ex)))))
  (testing "Missing or invalid opts yield nil"
    (is nil? (http/->Executor {}))
    (is nil? (http/->Executor {:threads -1})))
  (is (instance? java.util.concurrent.ThreadPoolExecutor (http/->Executor {:threads 2}))))

(deftest uri-with-query-params-test
  (when (resolve `i/uri-with-query)
    (is (=
         "https://borkdude:foobar@foobar.net:80/single%2felement?q=%26moo#/dude"
         (str (#'i/uri-with-query (java.net.URI. "https://borkdude:foobar@foobar.net:80/single%2felement#/dude")
                                  "q=%26moo"))))
    (is (=
         "https://borkdude:foobar@foobar.net:80/single%2felement?q=1&q=%26moo#/dude"
         (str (#'i/uri-with-query (java.net.URI. "https://borkdude:foobar@foobar.net:80/single%2felement?q=1#/dude")
                                  "q=%26moo"))))
    (testing "existing query, fragment and user info are not decoded"
      (is (=
           "https://example.com/search?q=a%26b&page=2"
           (str (#'i/uri-with-query (java.net.URI. "https://example.com/search?q=a%26b")
                                    "page=2"))))
      (is (=
           "https://example.com/search?q=a%20b&page=2"
           (str (#'i/uri-with-query (java.net.URI. "https://example.com/search?q=a%20b")
                                    "page=2"))))
      (is (=
           "https://example.com/p?a=1&page=2#foo%20bar"
           (str (#'i/uri-with-query (java.net.URI. "https://example.com/p?a=1#foo%20bar")
                                    "page=2"))))
      (is (=
           "https://user:p%40ss@example.com/p?a=1&page=2"
           (str (#'i/uri-with-query (java.net.URI. "https://user:p%40ss@example.com/p?a=1")
                                    "page=2")))))))

(deftest ring-client-test
  (testing "inputstring body"
    (doseq [resp [(http/get "https://clojure.org"
                            {:client (fn [_req]
                                       {:body "Hello"
                                        :clojure true})})
                  (http/get "https://clojure.org"
                            {:client (fn [req]
                                       {:body (java.io.ByteArrayInputStream. (.getBytes "Hello"))
                                        :clojure (= "https://clojure.org" (str (:uri req)))})})
                  (http/get "https://clojure.org"
                            {:client (fn [_req]
                                       {:body (java.io.StringReader. "Hello")
                                        :clojure true})})]]
      (is (:clojure resp))
      (is (= "Hello" (:body resp))))))

(deftest leniency-test
  (is (http/get "http://localhost:12233/200"))
  (is (http/request {:method :get
                      :uri "http://localhost:12233/200"}))
  (is (http/request {:request-method :get
                     :uri "http://localhost:12233/200"}))
  (is (http/request {:request-method :get
                     :url "http://localhost:12233/200"})))

(comment
  (run-server)
  (stop-server))
