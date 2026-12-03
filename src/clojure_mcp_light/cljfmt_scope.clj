(ns clojure-mcp-light.cljfmt-scope
  "Format only the top-level forms an edit changed.

  Running cljfmt over a whole file after an edit also rewrites code the edit
  never touched whenever the project is not already cljfmt-clean. Here the old
  and new text are split into top-level forms; a new form whose exact text is
  not among the old forms counts as changed, and only those forms take their
  formatted text. Every other byte of the file stays as it was."
  (:require [rewrite-clj.node :as n]
            [rewrite-clj.parser :as p]))

(def ^:private separator-tags #{:whitespace :newline :comma})

(defn- top-level-nodes
  "Children of the parsed file, in order. Each is a rewrite-clj node with
  :row/:col position metadata."
  [s]
  (n/children (p/parse-string-all s)))

(defn- form? [node]
  (not (separator-tags (n/tag node))))

(defn changed-form-indexes
  "Indexes (into the forms of `new-text`, separators excluded) of the
  top-level forms whose exact text does not appear in `old-text`. Old forms
  are counted as a multiset, so a form that now appears twice but appeared
  once before counts as changed once."
  [old-text new-text]
  (let [old-counts (frequencies (map n/string (filter form? (top-level-nodes old-text))))]
    (loop [[form & more] (filter form? (top-level-nodes new-text))
           i 0
           counts old-counts
           changed #{}]
      (if-not form
        changed
        (let [text (n/string form)]
          (if (pos? (get counts text 0))
            (recur more (inc i) (update counts text dec) changed)
            (recur more (inc i) counts (conj changed i))))))))

(defn format-changed-forms
  "Returns `new-text` with each top-level form that is not in `old-text`
  replaced by its text in `formatted-text` (cljfmt's output for the whole of
  `new-text`). Separators between forms are kept from `new-text`.

  Returns `new-text` unchanged when the formatted text has a different number
  of top-level forms. A changed form whose formatted text starts at a
  different column is left as it is, since its inner indentation would no
  longer line up."
  [old-text new-text formatted-text]
  (let [new-nodes (top-level-nodes new-text)
        new-forms (filterv form? new-nodes)
        fmt-forms (filterv form? (top-level-nodes formatted-text))]
    (if (not= (count new-forms) (count fmt-forms))
      new-text
      (let [changed (changed-form-indexes old-text new-text)]
        (loop [[node & more] new-nodes
               i 0
               out (StringBuilder.)]
          (cond
            (nil? node) (str out)

            (not (form? node))
            (recur more i (.append out (n/string node)))

            :else
            (let [fmt (nth fmt-forms i)
                  use-fmt? (and (changed i)
                                (= (:col (meta node)) (:col (meta fmt))))]
              (recur more (inc i)
                     (.append out (n/string (if use-fmt? fmt node)))))))))))
