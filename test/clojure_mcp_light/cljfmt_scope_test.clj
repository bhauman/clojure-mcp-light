(ns clojure-mcp-light.cljfmt-scope-test
  (:require [babashka.fs :as fs]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [clojure-mcp-light.cljfmt-scope :as cs]
            [clojure-mcp-light.hook :as hook]))

(defn- fmt [s] (hook/cljfmt-string s (hook/load-cljfmt-config ".")))

(defn- scoped [old new] (cs/format-changed-forms old new (fmt new)))

;; Two forms that cljfmt's defaults would reindent, around one we edit.
(def ^:private untouched-a "(defn a [x]\n(inc x))")
(def ^:private untouched-b "(defn b [x]\n      (dec x))")

(deftest changed-form-indexes-test
  (testing "only forms whose text is new count as changed"
    (is (= #{1} (cs/changed-form-indexes "(a)\n(b)\n(c)\n" "(a)\n(B)\n(c)\n"))))
  (testing "old forms are a multiset"
    (is (= #{1} (cs/changed-form-indexes "(a)\n" "(a)\n(a)\n"))))
  (testing "comments are forms too"
    (is (= #{0} (cs/changed-form-indexes ";; old\n(a)\n" ";; new\n(a)\n")))))

(deftest format-changed-forms-test
  (let [old (str untouched-a "\n\n(defn c [x] x)\n\n" untouched-b "\n")]
    (testing "an edited form is formatted and untouched forms keep their text (#35)"
      (let [new (str untouched-a "\n\n(defn c [x]\n(* 2 x))\n\n" untouched-b "\n")
            out (scoped old new)]
        (is (= (str untouched-a "\n\n(defn c [x]\n  (* 2 x))\n\n" untouched-b "\n") out))
        ;; whole-file cljfmt would have changed the untouched forms too
        (is (not= out (fmt new)))))

    (testing "nothing changes when the edit is already formatted"
      (let [new (str untouched-a "\n\n(defn c [x] (* 2 x))\n\n" untouched-b "\n")]
        (is (= new (scoped old new)))))

    (testing "a new form added by the edit is formatted"
      (let [new (str old "\n(defn d [x]\n(str x))\n")]
        (is (string/ends-with? (scoped old new) "(defn d [x]\n  (str x))\n"))
        (is (string/starts-with? (scoped old new) untouched-a))))

    (testing "with no old text every form is formatted"
      (let [new (str untouched-a "\n")]
        (is (= (fmt new) (scoped "" new)))))

    (testing "a changed form that cljfmt would move to another column is left alone"
      (let [new (str old "  (defn e [x]\n(str x))\n")]
        (is (= new (scoped old new)))))

    (testing "the text is left alone when formatting changes the number of forms"
      (is (= "(a) (b)" (cs/format-changed-forms "" "(a) (b)" "(a)"))))))

(deftest post-edit-hook-scope-test
  (let [dir (fs/create-temp-dir)
        file (str (fs/path dir "f.clj"))
        session (str "scope-test-" (System/nanoTime))
        old (str untouched-a "\n\n(defn c [x] x)\n\n" untouched-b "\n")
        new (str untouched-a "\n\n(defn c [x]\n(* 2 x))\n\n" untouched-b "\n")
        edit! (fn [scope]
                (spit file old)
                (binding [hook/*enable-cljfmt* true
                          hook/*cljfmt-scope* scope]
                  (hook/process-hook {:hook_event_name "PreToolUse" :tool_name "Edit"
                                      :session_id session
                                      :tool_input {:file_path file}})
                  (spit file new)
                  (hook/process-hook {:hook_event_name "PostToolUse" :tool_name "Edit"
                                      :session_id session
                                      :tool_input {:file_path file}
                                      :tool_response {:success true}}))
                (slurp file))]
    (try
      (testing "--cljfmt-scope edited formats only the edited form"
        (is (= (str untouched-a "\n\n(defn c [x]\n  (* 2 x))\n\n" untouched-b "\n")
               (edit! :edited))))
      (testing "--cljfmt-scope file formats the whole file"
        (is (= (fmt new) (edit! :file))))
      (finally
        (fs/delete-tree dir)))))
