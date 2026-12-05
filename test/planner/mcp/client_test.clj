(ns planner.mcp.client-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [planner.mcp.client :as client]))

(defn- resolve-var [qualified-sym]
  (#'client/plumcp-var qualified-sym))

(deftest require-qualified-var-symbol-throws
  (is (thrown? Exception
               (require 'plumcp.core.client.stdio-client-transport/run-command))
      "(require) с qualified var ищет run_command на classpath и падает"))

(deftest plumcp-var-resolves-plumcp-api-fns
  (testing "stdio run-command"
    (is (ifn? (resolve-var 'plumcp.core.client.stdio-client-transport/run-command))))
  (testing "mcp-client fns"
    (is (ifn? (resolve-var 'plumcp.core.api.mcp-client/make-mcp-client)))
    (is (ifn? (resolve-var 'plumcp.core.api.mcp-client/initialize-and-notify!)))
    (is (ifn? (resolve-var 'plumcp.core.api.mcp-client/call-tool)))
    (is (ifn? (resolve-var 'plumcp.core.api.mcp-client/list-tools)))))

(deftest make-client-is-macro-src-uses-make-mcp-client
  (resolve-var 'plumcp.core.api.mcp-client/make-mcp-client)
  (is (true? (:macro (meta (ns-resolve 'plumcp.core.api.mcp-client 'make-client))))
      "make-client — макрос, его нельзя dereference и вызывать как fn")
  (let [src (slurp (io/file "src/planner/mcp/client.clj"))]
    (is (nil? (re-find #"mcp-client/make-client[^-]" src))
        "client.clj не должен ссылаться на mcp-client/make-client (макрос)")
    (is (some? (re-find #"make-mcp-client" src)))))