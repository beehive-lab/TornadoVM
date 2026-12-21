# Configuration file for the Sphinx documentation builder.

# -- Project information

project = "TornadoVM"
copyright = "2013-2025, APT Group, Department of Computer Science"
author = "The University of Manchester"

release = "v8.3.1"
version = "v8.3.1"

# -- General configuration

extensions = [
    "sphinx.ext.duration",
    "sphinx.ext.doctest",
    "sphinx.ext.autodoc",
    "sphinx.ext.autosummary",
    "sphinx.ext.intersphinx",
    "sphinx.ext.autosectionlabel",
    "sphinx_rtd_theme",
]

intersphinx_mapping = {
    "python": ("https://docs.python.org/3/", None),
    "sphinx": ("https://www.sphinx-doc.org/en/master/", None),
}
intersphinx_disabled_domains = ["std"]

templates_path = ["_templates"]

# -- Options for HTML output

html_theme = "sphinx_rtd_theme"
html_static_path = ["_static"]
html_extra_path = ["../../llms.txt"]
html_css_files = ["custom.css"]

# -- Options for EPUB output
epub_show_urls = "footnote"
