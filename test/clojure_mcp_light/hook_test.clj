(ns clojure-mcp-light.hook-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure-mcp-light.hook :as hook]
            [babashka.fs :as fs]))

(deftest clojure-file?-test
  (testing "identifies Clojure files by extension"
    (is (hook/clojure-file? "test.clj"))
    (is (hook/clojure-file? "test.cljs"))
    (is (hook/clojure-file? "test.cljc"))
    (is (hook/clojure-file? "test.cljd"))
    (is (hook/clojure-file? "test.jolt"))
    (is (hook/clojure-file? "test.bb"))
    (is (hook/clojure-file? "test.lpy"))
    (is (hook/clojure-file? "config.edn")))

  (testing "case-insensitive extension matching"
    (is (hook/clojure-file? "test.CLJ"))
    (is (hook/clojure-file? "test.CLJS"))
    (is (hook/clojure-file? "test.CLJD"))
    (is (hook/clojure-file? "test.JOLT"))
    (is (hook/clojure-file? "test.EDN"))
    (is (hook/clojure-file? "test.LPY")))

  (testing "identifies files with Babashka shebang"
    (let [temp-file (str (fs/create-temp-file {:prefix "test-bb-" :suffix ".sh"}))]
      (try
        (spit temp-file "#!/usr/bin/env bb\n(println \"hello\")" :encoding "UTF-8")
        (is (hook/clojure-file? temp-file))
        (finally
          (fs/delete-if-exists temp-file))))

    (let [temp-file (str (fs/create-temp-file {:prefix "test-bb-" :suffix ".sh"}))]
      (try
        (spit temp-file "#!/usr/bin/bb\n(println \"hello\")" :encoding "UTF-8")
        (is (hook/clojure-file? temp-file))
        (finally
          (fs/delete-if-exists temp-file))))

    (let [temp-file (str (fs/create-temp-file {:prefix "test-bb-" :suffix ".sh"}))]
      (try
        (spit temp-file "#!/usr/local/bin/bb --nrepl-server 1667\n(println \"hello\")" :encoding "UTF-8")
        (is (hook/clojure-file? temp-file))
        (finally
          (fs/delete-if-exists temp-file)))))

  (testing "rejects files without Babashka shebang"
    (let [temp-file (str (fs/create-temp-file {:prefix "test-bash-" :suffix ".sh"}))]
      (try
        (spit temp-file "#!/bin/bash\necho \"hello\"" :encoding "UTF-8")
        (is (nil? (hook/clojure-file? temp-file)))
        (finally
          (fs/delete-if-exists temp-file)))))

  (testing "rejects non-Clojure files"
    (is (nil? (hook/clojure-file? "test.js")))
    (is (nil? (hook/clojure-file? "test.py")))
    (is (nil? (hook/clojure-file? "README.md")))
    (is (nil? (hook/clojure-file? "package.json"))))

  (testing "handles nil file path"
    (is (nil? (hook/clojure-file? nil))))

  (testing "handles non-existent file without error"
    (is (nil? (hook/clojure-file? "/nonexistent/file.xyz")))))

(deftest process-hook-test
  (testing "allows non-Clojure files through unchanged"
    (let [hook-input {:hook_event_name "PreToolUse"
                      :tool_name "Write"
                      :tool_input {:file_path "test.js"
                                   :content "console.log('hello')"}}
          result (hook/process-hook hook-input)]
      (is (nil? result))))

  (testing "allows valid Clojure code through unchanged"
    (let [hook-input {:hook_event_name "PreToolUse"
                      :tool_name "Write"
                      :tool_input {:file_path "test.clj"
                                   :content "(def x 1)"}}
          result (hook/process-hook hook-input)]
      (is (nil? result))))

  (testing "fixes delimiter errors in Write operations"
    (let [hook-input {:hook_event_name "PreToolUse"
                      :tool_name "Write"
                      :tool_input {:file_path "test.clj"
                                   :content "(def x 1"}}
          result (hook/process-hook hook-input)]
      (is (map? result))
      (is (= "(def x 1)"
             (get-in result [:hookSpecificOutput :updatedInput :content])))))

  (testing "allows Edit operations for Clojure files"
    (let [hook-input {:hook_event_name "PreToolUse"
                      :tool_name "Edit"
                      :tool_input {:file_path "test.clj"
                                   :old_string "(def x 1)"
                                   :new_string "(def x 2)"}
                      :session_id "test-session"}
          result (hook/process-hook hook-input)]
      (is (nil? result)))))

(deftest run-cljfmt-uses-user-config-test
  (let [dir (fs/create-temp-dir)
        file (str (fs/path dir "f.clj"))
        default-ok "(defn f [x]\n  (alet [v (get x :k)]\n        {:one 1}))\n"]
    (try
      (testing "a file that is correct under cljfmt defaults but not under the user's config is formatted (#31)"
        (spit (str (fs/path dir ".cljfmt.edn")) "{:extra-indents {alet [[:block 1]]}}")
        (spit file default-ok)
        (binding [hook/*enable-cljfmt* true]
          (is (true? (hook/run-cljfmt file))))
        (is (= "(defn f [x]\n  (alet [v (get x :k)]\n    {:one 1}))\n" (slurp file))))
      (testing "the same file is left alone when no config overrides the defaults"
        (fs/delete (fs/path dir ".cljfmt.edn"))
        (spit file default-ok)
        (binding [hook/*enable-cljfmt* true]
          (is (false? (hook/run-cljfmt file))))
        (is (= default-ok (slurp file))))
      (finally
        (fs/delete-tree dir)))))

(deftest bitbake-bb-files-test
  (let [recipe "SUMMARY = \"test\"\nLICENSE = \"MIT\"\ninherit pypi\n\nSRC_URI[md5sum] = \"deadbeef\"\n"
        script "#!/usr/bin/env bb\n(require '[babashka.fs :as fs])\n(println (fs/cwd))\n"
        no-shebang "(ns tasks)\n\n(defn build []\n  (println \"building\"))\n"]
    (testing "Babashka scripts with and without a shebang are Clojure"
      (is (hook/clojure-file? "script.bb" script))
      (is (hook/clojure-file? "tasks.bb" no-shebang))
      (is (hook/clojure-file? "new-file-not-on-disk.bb")))
    (testing "BitBake recipes are not Clojure (#29)"
      (is (not (hook/clojure-file? "python3-foo_0.1.0.bb" recipe)))
      (is (not (hook/clojure-file? "meta-x/recipes-devtools/foo/foo_1.0.bb")))
      (is (not (hook/clojure-file? "recipes-core/images/core-image.bb" no-shebang))))
    (testing "BitBake detection reads the file from disk when no content is given"
      (let [dir (fs/create-temp-dir)
            f (str (fs/path dir "foo_1.0.bb"))]
        (try
          (spit f recipe)
          (is (not (hook/clojure-file? f)))
          (spit f no-shebang)
          (is (hook/clojure-file? f))
          (finally (fs/delete-tree dir)))))
    (testing "PreToolUse:Write leaves a BitBake recipe alone"
      (is (nil? (hook/process-hook
                 {:hook_event_name "PreToolUse"
                  :tool_name "Write"
                  :tool_input {:file_path "/tmp/python3-foo_0.1.0.bb"
                               :content (str recipe "do_install() {\n  install -d ${D}\n")}}))))))
